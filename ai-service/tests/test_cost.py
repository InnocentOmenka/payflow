from fastapi.testclient import TestClient


def test_cost_estimate_uses_both_rates(client: TestClient) -> None:
    response = client.post('/api/v1/usage/estimate', json={
        'input_tokens': 1000, 'output_tokens': 500,
        'input_price_per_million': '2', 'output_price_per_million': '4',
    })
    assert response.status_code == 200
    assert response.json() == {'estimated_cost': '0.004', 'currency': 'USD'}


def test_cost_rejects_negative_rates(client: TestClient) -> None:
    response = client.post('/api/v1/usage/estimate', json={
        'input_tokens': 1, 'output_tokens': 0,
        'input_price_per_million': '-1', 'output_price_per_million': '0',
    })
    assert response.status_code == 400
