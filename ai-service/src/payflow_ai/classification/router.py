from fastapi import APIRouter, Depends, Request
from pydantic import BaseModel, ConfigDict, Field, field_validator
from payflow_ai.classification.service import ClassificationResult, classify
from payflow_ai.errors import ApiError
from payflow_ai.security.authorization import Principal
from payflow_ai.security.dependencies import require_scope

router = APIRouter(prefix="/classifications", tags=["classification"])


class ComplaintRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: str = Field(min_length=1, max_length=2000)

    @field_validator("text")
    @classmethod
    def validate_text(cls, value):
        value = value.strip()
        if not value or "\x00" in value:
            raise ValueError("Invalid complaint")
        return value


@router.post("/complaints", response_model=ClassificationResult)
async def complaint(body: ComplaintRequest, request: Request, owner: Principal = Depends(require_scope("ai:classify"))):
    provider = getattr(request.app.state, "classifier", None)
    if provider is None or getattr(provider, "customer_data_safe", False) is not True:
        raise ApiError(code="CLASSIFIER_NOT_CONFIGURED", message="Classification is not configured.", status_code=503)
    try:
        return await classify(body.text, provider, request.app.state.settings.classification_confidence_threshold)
    except Exception as exc:
        raise ApiError(code="CLASSIFIER_ERROR", message="Classification could not be completed.", status_code=502) from exc
