import pytest
from payflow_ai.retrieval.similarity import cosine_similarity


def test_cosine_similarity():
    assert cosine_similarity([1, 0], [1, 0]) == pytest.approx(1)
    assert cosine_similarity([1, 0], [0, 1]) == pytest.approx(0)
    assert cosine_similarity([1e300, 0], [-1e300, 0]) == pytest.approx(-1)


@pytest.mark.parametrize("left,right", [([], []), ([1], [1, 2]), ([0], [1]), ([float('nan')], [1])])
def test_invalid_vectors(left, right):
    with pytest.raises(ValueError):
        cosine_similarity(left, right)
