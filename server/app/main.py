import math
import uuid
from collections.abc import Iterator
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, HTTPException
from sqlalchemy import delete, func, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from .database import Base, SessionLocal, engine
from .models import MAX_STOCK, Category, Device, Discrepancy, Movement, Product, Quota, now_millis
from .schemas import (CategoryIn, CountIn, CountResult, DeviceIn, DiscrepancyOut, MovementIn,
                      MovementResult, ProductIn, ProductOut, ProductState)

HOUR_MS = 3_600_000
# A device that has not synced for a week no longer counts as working in the warehouse.
ACTIVE_DEVICE_MS = 7 * 24 * HOUR_MS


@asynccontextmanager
async def lifespan(_app: FastAPI):
    Base.metadata.create_all(engine)
    yield


app = FastAPI(title="StockFlow API", version="0.3.0", lifespan=lifespan)


def get_db() -> Iterator[Session]:
    with SessionLocal() as session:
        yield session


def now() -> int:
    # Tests replace this to move time forward.
    return now_millis()


@app.get("/health")
def health() -> dict:
    # Also names the database in use, so a demo can show it is PostgreSQL or SQLite.
    return {"status": "ok", "database": engine.dialect.name}


@app.put("/categories/{category_id}")
def upsert_category(category_id: str, body: CategoryIn, db: Session = Depends(get_db)) -> dict:
    same_name = db.scalar(select(Category).where(Category.name == body.name))
    if same_name is not None and same_name.id != category_id:
        raise HTTPException(409, "Bu adla başka bir kategori sunucuda var.")
    category = db.get(Category, category_id)
    if category is None:
        db.add(Category(id=category_id, name=body.name, updated_at=body.updated_at))
    elif body.updated_at >= category.updated_at:
        category.name, category.updated_at = body.name, body.updated_at
    db.commit()
    return {"id": category_id}


def _product_out(product: Product, applied: bool = True) -> ProductOut:
    return ProductOut(id=product.id, name=product.name, category_id=product.category_id,
                      server_stock=product.stock, quota_total=product.quota_total,
                      offline_hours=product.offline_hours, max_out_per_hour=product.max_out_per_hour,
                      reserve_pct=product.reserve_pct, applied=applied)


@app.put("/products/{product_id}", response_model=ProductOut)
def upsert_product(product_id: str, body: ProductIn, db: Session = Depends(get_db)) -> ProductOut:
    if body.category_id is not None and db.get(Category, body.category_id) is None:
        raise HTTPException(404, "Kategori henüz sunucuda yok.")
    product = db.get(Product, product_id)
    applied = True
    details = dict(name=body.name, category_id=body.category_id, updated_at=body.updated_at,
                   offline_hours=body.offline_hours, max_out_per_hour=body.max_out_per_hour,
                   reserve_pct=body.reserve_pct)
    if product is None:
        product = Product(id=product_id, stock=0, quota_total=0, **details)
        db.add(product)
    elif body.updated_at >= product.updated_at:
        # Simple last-write-wins for product details. Stock is never set here.
        for key, value in details.items():
            setattr(product, key, value)
    else:
        applied = False
    db.commit()
    return _product_out(product, applied)


@app.get("/products", response_model=list[ProductOut])
def list_products(db: Session = Depends(get_db)) -> list[ProductOut]:
    return [_product_out(p) for p in db.scalars(select(Product).order_by(Product.name)).all()]


@app.get("/movements")
def list_movements(limit: int = 50, db: Session = Depends(get_db)) -> list[dict]:
    rows = db.scalars(select(Movement).order_by(Movement.received_at.desc()).limit(limit)).all()
    return [{"id": m.id, "product_id": m.product_id, "device_id": m.device_id, "type": m.type,
             "kind": m.kind, "quantity": m.quantity, "note": m.note, "status": m.status,
             "reason": m.reason} for m in rows]


# --- Quotas ---

def _reclaim_expired(db: Session, product_id: str, t: int) -> None:
    """Gives expired quotas back to the free stock."""
    # RETURNING sums only rows this transaction really deleted, so two requests can't reclaim twice.
    amounts = db.execute(delete(Quota)
                         .where(Quota.product_id == product_id, Quota.expires_at <= t)
                         .returning(Quota.amount)).scalars().all()
    if sum(amounts):
        db.execute(update(Product).where(Product.id == product_id)
                   .values(quota_total=Product.quota_total - sum(amounts)))


def _lock_product(db: Session, product_id: str) -> Product | None:
    # FOR UPDATE: other requests on this product wait until we commit (PostgreSQL).
    return db.execute(select(Product).where(Product.id == product_id).with_for_update()
                      .execution_options(populate_existing=True)).scalar_one_or_none()


def _active_devices(db: Session, t: int) -> int:
    return max(1, db.scalar(select(func.count()).select_from(Device)
                            .where(Device.last_seen >= t - ACTIVE_DEVICE_MS)) or 0)


def threshold_for(product: Product, devices: int) -> int:
    # The most all devices together can take out while offline. Stock at or above it cannot run
    # out before they sync again, so no quota is needed.
    return devices * product.max_out_per_hour * product.offline_hours


@app.post("/devices/{device_id}/refresh", response_model=list[ProductState])
def refresh_device(device_id: str, body: DeviceIn, db: Session = Depends(get_db)) -> list[ProductState]:
    """Called by a phone at the end of every sync: registers it and hands out its quotas."""
    t = now()
    device = db.get(Device, device_id)
    if device is None:
        db.add(Device(id=device_id, name=body.name, last_seen=t))
    else:
        device.name, device.last_seen = body.name, t
    db.flush()
    devices = _active_devices(db, t)

    states = []
    for product_id in db.scalars(select(Product.id).order_by(Product.id)).all():
        _reclaim_expired(db, product_id, t)
        product = _lock_product(db, product_id)
        threshold = threshold_for(product, devices)
        mine = db.get(Quota, (device_id, product_id), populate_existing=True)
        lease = t + product.offline_hours * HOUR_MS

        if product.stock >= threshold:
            mode, amount = "FREE", 0
            if mine is not None:
                # Plenty of stock again: this device's quota goes back to the free stock.
                db.execute(delete(Quota).where(Quota.device_id == device_id, Quota.product_id == product_id))
                db.execute(update(Product).where(Product.id == product_id)
                           .values(quota_total=Product.quota_total - mine.amount))
        else:
            mode = "QUOTA"
            reserve = math.ceil(product.stock * product.reserve_pct / 100)
            target = (product.stock - reserve) // devices  # equal share of what is not reserved
            have = mine.amount if mine is not None else 0
            free = product.stock - product.quota_total
            extra = max(0, min(target - have, free - reserve))
            if extra and db.execute(update(Product)
                                    .where(Product.id == product_id,
                                           Product.quota_total + extra <= Product.stock)
                                    .values(quota_total=Product.quota_total + extra)).rowcount != 1:
                extra = 0  # another request took the free stock first
            amount = have + extra
            if mine is None:
                db.add(Quota(device_id=device_id, product_id=product_id, amount=amount, expires_at=lease))
            else:
                # Syncing renews the lease.
                db.execute(update(Quota).where(Quota.device_id == device_id, Quota.product_id == product_id)
                           .values(amount=Quota.amount + extra, expires_at=lease))
        states.append(ProductState(product_id=product_id, server_stock=product.stock, mode=mode,
                                   threshold=threshold, active_devices=devices, quota=amount,
                                   quota_expires_in=(lease - t) if mode == "QUOTA" else None,
                                   offline_hours=product.offline_hours))
    db.commit()
    return states


# --- Movements ---

@app.post("/movements", response_model=MovementResult)
def apply_movement(body: MovementIn, db: Session = Depends(get_db)) -> MovementResult:
    existing = db.get(Movement, body.id)
    if existing is not None:
        return _replay(existing, body, db)

    if db.get(Product, body.product_id) is None:
        raise HTTPException(404, "Ürün henüz sunucuda yok.")

    t = now()
    status, reason, shortage = "ACCEPTED", None, 0
    if body.type == "IN":
        stmt = (update(Product)
                .where(Product.id == body.product_id, Product.stock <= MAX_STOCK - body.quantity)
                .values(stock=Product.stock + body.quantity))
        if db.execute(stmt).rowcount != 1:
            status, reason = "REJECTED", "Stok üst sınırı aşılamaz."
    else:
        _reclaim_expired(db, body.product_id, t)
        mine = db.get(Quota, (body.device_id, body.product_id)) if body.device_id else None
        use = min(body.quantity, mine.amount) if mine is not None else 0
        # Check and change stock in ONE conditional UPDATE. The database locks the row while it
        # runs, so two devices cannot both pass the check with the same old stock value.
        # Other devices' quotas are not free stock: only (stock - quota_total) plus the part of
        # this device's own quota it uses here may be taken.
        stmt = (update(Product)
                .where(Product.id == body.product_id,
                       Product.stock - Product.quota_total + use >= body.quantity)
                .values(stock=Product.stock - body.quantity, quota_total=Product.quota_total - use))
        if db.execute(stmt).rowcount == 1:
            _use_quota(db, body, use)
        elif body.kind == "STANDARD":
            status, reason = "REJECTED", "Sunucuda yetersiz stok."
        else:
            # The goods already left the shelf: refusing the record would hide what happened.
            # Take what the records still have, and open a discrepancy for the rest.
            product = _lock_product(db, body.product_id)
            mine = db.get(Quota, (body.device_id, body.product_id),
                          populate_existing=True) if body.device_id else None
            use = min(body.quantity, mine.amount) if mine is not None else 0
            taken = max(0, product.stock - product.quota_total) + use
            shortage = body.quantity - taken
            db.execute(update(Product).where(Product.id == body.product_id)
                       .values(stock=Product.stock - taken, quota_total=Product.quota_total - use))
            _use_quota(db, body, use)
            status = "DISCREPANCY"
            reason = f"Kayıtlarda {shortage} adet eksik. Raf sayımı gerekli."

    movement = Movement(id=body.id, product_id=body.product_id, device_id=body.device_id,
                        type=body.type, kind=body.kind, quantity=body.quantity,
                        note=body.note.strip(), created_at=body.created_at,
                        status=status, reason=reason)
    db.add(movement)
    if shortage:
        db.add(Discrepancy(id=str(uuid.uuid4()), product_id=body.product_id, movement_id=body.id,
                           shortage=shortage, status="OPEN", created_at=t))
    try:
        db.commit()
    except IntegrityError:
        # The same ID arrived twice at the same moment and the other request won.
        # Rolling back also undoes our stock change, then we answer like a normal retry.
        db.rollback()
        existing = db.get(Movement, body.id)
        if existing is None:
            raise
        return _replay(existing, body, db)
    return _result(movement, db, replayed=False)


def _use_quota(db: Session, body: MovementIn, use: int) -> None:
    if use:
        db.execute(update(Quota).where(Quota.device_id == body.device_id, Quota.product_id == body.product_id)
                   .values(amount=Quota.amount - use))


def _replay(existing: Movement, body: MovementIn, db: Session) -> MovementResult:
    same = (existing.product_id == body.product_id and existing.type == body.type
            and existing.kind == body.kind and existing.quantity == body.quantity
            and existing.note == body.note.strip())
    if not same:
        raise HTTPException(409, "Aynı işlem kimliği farklı içerikle gönderildi.")
    return _result(existing, db, replayed=True)


def _result(movement: Movement, db: Session, replayed: bool) -> MovementResult:
    stock = db.scalar(select(Product.stock).where(Product.id == movement.product_id))
    return MovementResult(id=movement.id, status=movement.status, reason=movement.reason,
                          server_stock=stock, replayed=replayed)


# --- Discrepancies ---

def _discrepancy_out(d: Discrepancy) -> DiscrepancyOut:
    return DiscrepancyOut(id=d.id, product_id=d.product_id, movement_id=d.movement_id,
                          shortage=d.shortage, status=d.status, created_at=d.created_at, counted=d.counted)


@app.get("/discrepancies", response_model=list[DiscrepancyOut])
def list_discrepancies(status: str = "OPEN", db: Session = Depends(get_db)) -> list[DiscrepancyOut]:
    rows = db.scalars(select(Discrepancy).where(Discrepancy.status == status)
                      .order_by(Discrepancy.created_at)).all()
    return [_discrepancy_out(d) for d in rows]


@app.post("/products/{product_id}/count", response_model=CountResult)
def count_product(product_id: str, body: CountIn, db: Session = Depends(get_db)) -> CountResult:
    """A shelf count: the counted amount becomes the truth and closes the product's discrepancies."""
    product = _lock_product(db, product_id)
    if product is None:
        raise HTTPException(404, "Ürün bulunamadı.")
    t = now()
    delta = body.counted - product.stock
    # Quotas were cut from the old, wrong number. Drop them; devices get new ones at their next sync.
    db.execute(delete(Quota).where(Quota.product_id == product_id))
    db.execute(update(Product).where(Product.id == product_id)
               .values(stock=body.counted, quota_total=0))
    movement_id, kind = None, None
    if delta:
        movement_id, kind = str(uuid.uuid4()), ("IN" if delta > 0 else "OUT")
        db.add(Movement(id=movement_id, product_id=product_id, type=kind, kind="COUNT",
                        quantity=abs(delta), note="Sayım düzeltmesi", created_at=t,
                        status="ACCEPTED", reason=None))
    db.execute(update(Discrepancy)
               .where(Discrepancy.product_id == product_id, Discrepancy.status == "OPEN")
               .values(status="RESOLVED", counted=body.counted, resolved_at=t))
    db.commit()
    return CountResult(product_id=product_id, server_stock=body.counted, delta=delta,
                       movement_id=movement_id, type=kind)
