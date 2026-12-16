"""Offline token cost estimation; no provider requests or stored data."""
from fastapi import APIRouter
from payflow_ai.usage.cost import CostEstimate, CostRequest, estimate_cost

router = APIRouter(prefix="/usage", tags=["usage"])


@router.post("/estimate", response_model=CostEstimate)
def estimate(request: CostRequest) -> CostEstimate:
    return estimate_cost(request)
