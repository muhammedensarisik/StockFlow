import time

from sqlalchemy import BigInteger, CheckConstraint, ForeignKey, Integer, String
from sqlalchemy.orm import Mapped, mapped_column

from .database import Base

MAX_STOCK = 1_000_000_000


def now_millis() -> int:
    return int(time.time() * 1000)


class Category(Base):
    __tablename__ = "categories"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    name: Mapped[str] = mapped_column(String(100), unique=True)
    updated_at: Mapped[int] = mapped_column(BigInteger)


class Product(Base):
    __tablename__ = "products"
    # Last line of defence: even a buggy query cannot store negative stock, and the quotas handed
    # to devices can never add up to more than the stock that exists.
    __table_args__ = (
        CheckConstraint(f"stock >= 0 AND stock <= {MAX_STOCK}", name="stock_in_range"),
        CheckConstraint("quota_total >= 0 AND quota_total <= stock", name="quota_within_stock"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    name: Mapped[str] = mapped_column(String(100))
    category_id: Mapped[str | None] = mapped_column(ForeignKey("categories.id"), index=True)
    updated_at: Mapped[int] = mapped_column(BigInteger)
    # Central stock. Only accepted movements and count corrections change it.
    stock: Mapped[int] = mapped_column(BigInteger, default=0)
    # Sum of all quotas currently held by devices. Kept on the product row so the stock check
    # and the quota check happen in one conditional UPDATE on one locked row.
    quota_total: Mapped[int] = mapped_column(BigInteger, default=0)
    # Quota settings, entered by the manager:
    #   threshold = active devices x max_out_per_hour x offline_hours
    # Above the threshold the devices together cannot empty the stock while offline.
    offline_hours: Mapped[int] = mapped_column(Integer, default=2)
    max_out_per_hour: Mapped[int] = mapped_column(Integer, default=10)
    reserve_pct: Mapped[int] = mapped_column(Integer, default=20)


class Device(Base):
    __tablename__ = "devices"

    # Created on the phone at first launch.
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    name: Mapped[str] = mapped_column(String(100))
    last_seen: Mapped[int] = mapped_column(BigInteger)


class Quota(Base):
    """Stock set aside for one device. Within it the device can sell offline and is never rejected."""
    __tablename__ = "quotas"
    __table_args__ = (CheckConstraint("amount >= 0", name="quota_not_negative"),)

    device_id: Mapped[str] = mapped_column(ForeignKey("devices.id"), primary_key=True)
    product_id: Mapped[str] = mapped_column(ForeignKey("products.id"), primary_key=True)
    amount: Mapped[int] = mapped_column(BigInteger)
    # A lease: when it runs out the server takes the quota back, so a lost phone cannot lock it forever.
    expires_at: Mapped[int] = mapped_column(BigInteger, index=True)


class Movement(Base):
    __tablename__ = "stock_movements"

    # The ID is created on the phone. Seeing it twice means "same request again", not a new movement.
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    product_id: Mapped[str] = mapped_column(ForeignKey("products.id"), index=True)
    device_id: Mapped[str | None] = mapped_column(String(36))
    type: Mapped[str] = mapped_column(String(3))
    # STANDARD: a sale or promise, rejected if stock is short.
    # PHYSICAL: goods already left the shelf; never rejected, a shortage opens a discrepancy.
    # COUNT: correction made by the server after a shelf count.
    kind: Mapped[str] = mapped_column(String(8), default="STANDARD")
    quantity: Mapped[int] = mapped_column(BigInteger)
    note: Mapped[str] = mapped_column(String(500))
    created_at: Mapped[int] = mapped_column(BigInteger)
    # ACCEPTED, REJECTED or DISCREPANCY. A rejected movement is kept, never silently deleted.
    status: Mapped[str] = mapped_column(String(12))
    reason: Mapped[str | None] = mapped_column(String(200))
    received_at: Mapped[int] = mapped_column(BigInteger, default=now_millis)


class Discrepancy(Base):
    """A physical exit the records could not cover: the shelf must be counted."""
    __tablename__ = "discrepancies"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    product_id: Mapped[str] = mapped_column(ForeignKey("products.id"), index=True)
    movement_id: Mapped[str] = mapped_column(String(36))
    shortage: Mapped[int] = mapped_column(BigInteger)
    status: Mapped[str] = mapped_column(String(8), default="OPEN")  # OPEN or RESOLVED
    created_at: Mapped[int] = mapped_column(BigInteger)
    counted: Mapped[int | None] = mapped_column(BigInteger)
    resolved_at: Mapped[int | None] = mapped_column(BigInteger)
