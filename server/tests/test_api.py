import os
from concurrent.futures import ThreadPoolExecutor

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.orm import sessionmaker

from app.database import Base, make_engine
from app.main import app, get_db


@pytest.fixture
def client(tmp_path):
    # TEST_DATABASE_URL runs the same tests on PostgreSQL (its tables are dropped before every test).
    # Otherwise a real SQLite file (not :memory:) so parallel requests use separate connections.
    url = os.getenv("TEST_DATABASE_URL") or f"sqlite:///{tmp_path / 'test.db'}"
    engine = make_engine(url)
    Base.metadata.drop_all(engine)
    Base.metadata.create_all(engine)
    Session = sessionmaker(bind=engine, expire_on_commit=False)

    def override():
        with Session() as session:
            yield session

    app.dependency_overrides[get_db] = override
    yield TestClient(app)
    app.dependency_overrides.clear()
    engine.dispose()


def make_product(client, product_id="p1", stock=0, **settings):
    body = {"name": "Vida", "updated_at": 1, **settings}
    assert client.put(f"/products/{product_id}", json=body).status_code == 200
    if stock:
        assert move(client, f"seed-{product_id}", "IN", stock, product_id).json()["status"] == "ACCEPTED"


def move(client, movement_id, type_, quantity, product_id="p1", note="", device=None, kind="STANDARD"):
    return client.post("/movements", json={"id": movement_id, "product_id": product_id, "type": type_,
                                           "quantity": quantity, "note": note, "created_at": 1,
                                           "device_id": device, "kind": kind})


def refresh(client, device, product_id="p1"):
    states = client.post(f"/devices/{device}/refresh", json={"name": device}).json()
    return next(s for s in states if s["product_id"] == product_id)


def test_entry_and_exit_change_server_stock(client):
    make_product(client, stock=100)
    response = move(client, "m1", "OUT", 20)
    assert response.status_code == 200
    assert response.json() == {"id": "m1", "status": "ACCEPTED", "reason": None,
                               "server_stock": 80, "replayed": False}


def test_same_movement_sent_twice_is_applied_once(client):
    # The phone sent OUT 20, the answer was lost, the phone retries with the SAME id.
    make_product(client, stock=100)
    first = move(client, "m1", "OUT", 20).json()
    second = move(client, "m1", "OUT", 20).json()
    assert first["server_stock"] == 80
    assert second["server_stock"] == 80
    assert second["replayed"] is True


def test_same_id_with_different_content_is_refused(client):
    make_product(client, stock=100)
    move(client, "m1", "OUT", 20)
    assert move(client, "m1", "OUT", 30).status_code == 409
    assert client.get("/products").json()[0]["server_stock"] == 80


def test_insufficient_stock_is_rejected_and_kept(client):
    make_product(client, stock=10)
    result = move(client, "m1", "OUT", 11).json()
    assert result["status"] == "REJECTED"
    assert result["server_stock"] == 10
    # Rejected movement is stored, not silently dropped; a retry gets the same answer.
    assert move(client, "m1", "OUT", 11).json()["status"] == "REJECTED"
    assert client.get("/movements").json()[0]["status"] == "REJECTED"


def test_stock_may_reach_zero(client):
    make_product(client, stock=10)
    assert move(client, "m1", "OUT", 10).json()["server_stock"] == 0


def test_two_devices_cannot_oversell(client):
    # Both phones saw stock 10 while offline and each sold 7. Only one may succeed.
    make_product(client, stock=10)
    assert move(client, "phone-a", "OUT", 7).json()["status"] == "ACCEPTED"
    result = move(client, "phone-b", "OUT", 7).json()
    assert result["status"] == "REJECTED"
    assert result["server_stock"] == 3


def test_parallel_exits_never_make_stock_negative(client):
    make_product(client, stock=10)
    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(lambda i: move(client, f"m{i}", "OUT", 3).json(), range(8)))
    accepted = [r for r in results if r["status"] == "ACCEPTED"]
    assert len(accepted) == 3
    assert client.get("/products").json()[0]["server_stock"] == 1


def test_invalid_quantity_is_refused(client):
    make_product(client, stock=10)
    assert move(client, "m1", "OUT", 0).status_code == 422
    assert move(client, "m2", "OUT", -5).status_code == 422


def test_movement_for_unknown_product_is_refused(client):
    assert move(client, "m1", "IN", 5, product_id="missing").status_code == 404


def test_older_product_edit_does_not_overwrite_newer(client):
    client.put("/products/p1", json={"name": "Yeni ad", "updated_at": 200})
    stale = client.put("/products/p1", json={"name": "Eski ad", "updated_at": 100}).json()
    assert stale["applied"] is False
    assert stale["name"] == "Yeni ad"


# --- Quotas: threshold = devices x max_out_per_hour x offline_hours ---

# 5 devices x 2/hour x 2 hours = threshold 20.
SMALL = {"offline_hours": 2, "max_out_per_hour": 2, "reserve_pct": 20}


def test_plenty_of_stock_needs_no_quota(client):
    make_product(client, stock=100, **SMALL)
    state = refresh(client, "a")
    assert state["mode"] == "FREE"
    assert state["quota"] == 0
    assert state["threshold"] == 4  # 1 device x 2 x 2


def test_low_stock_is_split_into_equal_quotas_with_a_reserve(client):
    make_product(client, stock=50, **SMALL)
    for d in "abcde":
        refresh(client, d)  # register 5 devices: threshold 20 ... stock 50 is FREE
    assert refresh(client, "a")["mode"] == "FREE"
    move(client, "drop", "OUT", 40)  # stock 10 < 20 -> QUOTA
    states = [refresh(client, d) for d in "abcde"]
    assert all(s["mode"] == "QUOTA" for s in states)
    # reserve = ceil(10 x 20%) = 2, the other 8 split by 5 devices -> 1 each
    assert [s["quota"] for s in states] == [1, 1, 1, 1, 1]
    product = client.get("/products").json()[0]
    assert product["quota_total"] == 5
    assert states[0]["quota_expires_in"] == 2 * 3_600_000


def test_sale_within_own_quota_is_never_rejected(client):
    make_product(client, stock=10, offline_hours=1, max_out_per_hour=10, reserve_pct=0)
    a, b = refresh(client, "a"), refresh(client, "b")
    # 2 devices x 10 x 1 = 20 > 10 -> each device gets 5. First call saw 1 device (threshold 10).
    a = refresh(client, "a")
    assert (a["quota"], b["quota"]) == (5, 5)
    # Device b can only use its own 5. Asking for 6 is rejected even though stock is 10 ...
    assert move(client, "b1", "OUT", 6, device="b").json()["status"] == "REJECTED"
    # ... so device a's quota is still there when it comes back online.
    assert move(client, "a1", "OUT", 5, device="a").json()["status"] == "ACCEPTED"
    assert move(client, "b2", "OUT", 5, device="b").json()["status"] == "ACCEPTED"
    product = client.get("/products").json()[0]
    assert (product["server_stock"], product["quota_total"]) == (0, 0)


def test_device_without_quota_cannot_take_reserved_stock(client):
    make_product(client, stock=10, offline_hours=1, max_out_per_hour=10, reserve_pct=0)
    refresh(client, "a")
    refresh(client, "b")
    refresh(client, "a")  # a and b hold 5 each
    assert move(client, "x1", "OUT", 1).json()["status"] == "REJECTED"


def test_expired_quota_goes_back_to_free_stock(client, monkeypatch):
    import app.main as main
    t = 1_000_000
    monkeypatch.setattr(main, "now", lambda: t)
    make_product(client, stock=10, offline_hours=1, max_out_per_hour=10, reserve_pct=0)
    refresh(client, "a")
    refresh(client, "b")
    refresh(client, "a")
    assert move(client, "x1", "OUT", 10).json()["status"] == "REJECTED"
    monkeypatch.setattr(main, "now", lambda: t + 3_600_000)  # both leases ran out
    assert move(client, "x2", "OUT", 10).json()["status"] == "ACCEPTED"


def test_going_back_above_threshold_releases_quota(client):
    make_product(client, stock=10, offline_hours=1, max_out_per_hour=10, reserve_pct=0)
    refresh(client, "a")
    refresh(client, "b")
    assert refresh(client, "a")["quota"] == 5
    move(client, "in", "IN", 100)
    assert refresh(client, "a")["mode"] == "FREE"
    assert client.get("/products").json()[0]["quota_total"] == 5  # only b still holds one


# --- Physical exits and discrepancies ---

def test_physical_exit_is_never_rejected_and_opens_a_discrepancy(client):
    make_product(client, stock=5)
    result = move(client, "m1", "OUT", 8, kind="PHYSICAL").json()
    assert result["status"] == "DISCREPANCY"
    assert result["server_stock"] == 0  # stock is clamped, never negative
    [d] = client.get("/discrepancies").json()
    assert (d["shortage"], d["movement_id"], d["status"]) == (3, "m1", "OPEN")
    # A retry is replayed, it does not open a second discrepancy.
    assert move(client, "m1", "OUT", 8, kind="PHYSICAL").json()["replayed"] is True
    assert len(client.get("/discrepancies").json()) == 1


def test_physical_exit_does_not_eat_other_devices_quotas(client):
    make_product(client, stock=10, offline_hours=1, max_out_per_hour=10, reserve_pct=0)
    refresh(client, "a")
    refresh(client, "b")
    refresh(client, "a")  # a and b hold 5 each, nothing is free
    result = move(client, "p1", "OUT", 7, device="a", kind="PHYSICAL").json()
    assert result["status"] == "DISCREPANCY"
    assert result["server_stock"] == 5  # a used its own 5, the missing 2 became a discrepancy
    assert client.get("/discrepancies").json()[0]["shortage"] == 2
    assert move(client, "b1", "OUT", 5, device="b").json()["status"] == "ACCEPTED"


def test_physical_exit_with_enough_stock_is_just_accepted(client):
    make_product(client, stock=10)
    assert move(client, "m1", "OUT", 4, kind="PHYSICAL").json()["status"] == "ACCEPTED"
    assert client.get("/discrepancies").json() == []


def test_shelf_count_corrects_stock_and_closes_discrepancies(client):
    make_product(client, stock=5)
    move(client, "m1", "OUT", 8, kind="PHYSICAL")
    result = client.post("/products/p1/count", json={"counted": 2}).json()
    assert (result["server_stock"], result["delta"], result["type"]) == (2, 2, "IN")
    assert client.get("/discrepancies").json() == []
    assert client.get("/discrepancies", params={"status": "RESOLVED"}).json()[0]["counted"] == 2
    correction = client.get("/movements").json()[0]
    assert (correction["kind"], correction["quantity"]) == ("COUNT", 2)


def test_matching_count_records_no_movement(client):
    make_product(client, stock=5)
    result = client.post("/products/p1/count", json={"counted": 5}).json()
    assert (result["delta"], result["movement_id"]) == (0, None)


# --- Simulation: many devices, random offline periods ---

def test_simulation_keeps_invariants(client, monkeypatch):
    import random
    import app.main as main
    rng = random.Random(42)
    clock = {"t": 1_000_000}
    monkeypatch.setattr(main, "now", lambda: clock["t"])
    make_product(client, stock=60, offline_hours=2, max_out_per_hour=3, reserve_pct=20)
    devices = [f"d{i}" for i in range(5)]
    # What each phone believes it holds: (quota, lease end).
    held = {d: (0, 0) for d in devices}
    guaranteed = 0
    for step in range(400):
        clock["t"] += rng.randint(0, 20) * 60_000
        d = rng.choice(devices)
        action = rng.random()
        if action < 0.3:
            s = refresh(client, d)
            held[d] = (s["quota"], clock["t"] + (s["quota_expires_in"] or 0))
        elif action < 0.4:
            move(client, f"in{step}", "IN", rng.randint(1, 10), device=d)
        elif action < 0.5:
            client.post("/products/p1/count", json={"counted": rng.randint(0, 40)})
            held = {x: (0, 0) for x in devices}  # a count drops all quotas
        else:
            q = rng.randint(1, 4)
            kind = "PHYSICAL" if rng.random() < 0.2 else "STANDARD"
            r = move(client, f"m{step}", "OUT", q, device=d, kind=kind).json()
            amount, until = held[d]
            if q <= amount and clock["t"] < until:
                guaranteed += 1
                assert r["status"] == "ACCEPTED", (step, d, q, held[d], r)
            if r["status"] != "REJECTED" and clock["t"] < until:
                held[d] = (max(0, amount - q), until)
            assert kind == "STANDARD" or r["status"] != "REJECTED"
        product = client.get("/products").json()[0]
        assert 0 <= product["quota_total"] <= product["server_stock"]
    assert guaranteed > 10  # the guarantee was really exercised
