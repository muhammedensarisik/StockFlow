from typing import Literal

from pydantic import BaseModel, Field, field_validator

from .models import MAX_STOCK


class CategoryIn(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    updated_at: int

    @field_validator("name")
    @classmethod
    def strip_name(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("Ad boş olamaz.")
        return value


class ProductIn(CategoryIn):
    category_id: str | None = None
    offline_hours: int = Field(default=2, ge=1, le=72)
    max_out_per_hour: int = Field(default=10, ge=1, le=100_000)
    reserve_pct: int = Field(default=20, ge=0, le=90)


class ProductOut(BaseModel):
    id: str
    name: str
    category_id: str | None
    server_stock: int
    quota_total: int = 0
    offline_hours: int = 2
    max_out_per_hour: int = 10
    reserve_pct: int = 20
    # False when the server already had a newer version (last write wins).
    applied: bool = True


class MovementIn(BaseModel):
    id: str = Field(min_length=1, max_length=36)
    product_id: str
    device_id: str | None = Field(default=None, max_length=36)
    type: Literal["IN", "OUT"]
    kind: Literal["STANDARD", "PHYSICAL"] = "STANDARD"
    quantity: int = Field(ge=1, le=MAX_STOCK)
    note: str = Field(default="", max_length=500)
    created_at: int


class MovementResult(BaseModel):
    id: str
    status: Literal["ACCEPTED", "REJECTED", "DISCREPANCY"]
    reason: str | None
    server_stock: int
    # True when this ID was already processed and the stored result is returned again.
    replayed: bool = False


class DeviceIn(BaseModel):
    name: str = Field(default="Cihaz", max_length=100)


class ProductState(BaseModel):
    """What one device needs to work offline on one product until its next sync."""
    product_id: str
    server_stock: int
    mode: Literal["FREE", "QUOTA"]
    threshold: int
    active_devices: int
    quota: int
    # Milliseconds until the quota lease runs out; None without a quota.
    quota_expires_in: int | None
    offline_hours: int


class DiscrepancyOut(BaseModel):
    id: str
    product_id: str
    movement_id: str
    shortage: int
    status: str
    created_at: int
    counted: int | None


class CountIn(BaseModel):
    counted: int = Field(ge=0, le=MAX_STOCK)


class CountResult(BaseModel):
    product_id: str
    server_stock: int
    delta: int
    # The correction movement the server recorded; None when the count matched.
    movement_id: str | None
    type: Literal["IN", "OUT"] | None
