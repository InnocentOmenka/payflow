"""Estimate usage costs from explicitly supplied model prices.

Prices are per million tokens; estimates are not provider invoices.
"""
from decimal import Decimal

from pydantic import BaseModel, ConfigDict, Field


class CostRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    input_tokens: int = Field(ge=0, le=10**12)
    output_tokens: int = Field(ge=0, le=10**12)
    input_price_per_million: Decimal = Field(ge=0, le=10**6, allow_inf_nan=False)
    output_price_per_million: Decimal = Field(ge=0, le=10**6, allow_inf_nan=False)
    currency: str = Field(default="USD", min_length=3, max_length=3, pattern=r"^[A-Z]{3}$")


class CostEstimate(BaseModel):
    estimated_cost: Decimal
    currency: str


def estimate_cost(request: CostRequest) -> CostEstimate:
    total = (request.input_tokens * request.input_price_per_million +
             request.output_tokens * request.output_price_per_million) / Decimal(1_000_000)
    return CostEstimate(estimated_cost=total, currency=request.currency)
