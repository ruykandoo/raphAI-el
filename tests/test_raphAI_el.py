"""Tests for JARVIS-FOSS core components."""

import pytest
import asyncio
from fastapi.testclient import TestClient
from src.server.main import app
from src.agent.workflow import raphAI_el_workflow
from src.server.state import call_state_cache
from src.stt.engine import stt_engine

client = TestClient(app)


def test_health_check():
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "ok"


def test_langgraph_workflow_urgent():
    initial_state = {
        "call_sid": "CA12345",
        "caller_phone": "+15550001111",
        "transcript": [{"role": "caller", "text": "This is an urgent emergency!"}],
        "intent": "",
        "response": "",
        "authenticated": False,
    }
    result = raphAI_el_workflow.invoke(initial_state)
    assert result["intent"] == "urgent"
    assert "urgent" in result["response"].lower()


def test_langgraph_workflow_spam():
    initial_state = {
        "call_sid": "CA12346",
        "caller_phone": "+15550002222",
        "transcript": [{"role": "caller", "text": "We want to sell you insurance!"}],
        "intent": "",
        "response": "",
        "authenticated": False,
    }
    result = raphAI_el_workflow.invoke(initial_state)
    assert result["intent"] == "spam"
    assert "not interested" in result["response"].lower()


def test_langgraph_workflow_report():
    initial_state = {
        "call_sid": "CA12347",
        "caller_phone": "+15550003333",
        "transcript": [{"role": "caller", "text": "Here is my status report update for the deadline."}],
        "intent": "",
        "response": "",
        "authenticated": False,
    }
    result = raphAI_el_workflow.invoke(initial_state)
    assert result["intent"] == "report_checkin"
    assert "report" in result["response"].lower()


def test_langgraph_workflow_auth():
    initial_state = {
        "call_sid": "CA12348",
        "caller_phone": "+15550004444",
        "transcript": [{"role": "caller", "text": "My PIN is 1234"}],
        "intent": "",
        "response": "",
        "authenticated": False,
    }
    result = raphAI_el_workflow.invoke(initial_state)
    assert result["intent"] == "authenticate"
    assert result["authenticated"] is True


@pytest.mark.asyncio
async def test_call_state_cache_fallback():
    await call_state_cache.connect()
    await call_state_cache.set_call_state("test_sid", {"status": "active"})
    state = await call_state_cache.get_call_state("test_sid")
    assert isinstance(state, dict)
    assert state.get("status") == "active"
    await call_state_cache.close()
