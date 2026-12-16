"""LangGraph conversation workflow — FOSS LLM via Ollama.

Replaces the old stub reasoning engine with a real local LLM (Llama 3.2 via Ollama).
Intent classification + response generation, all running locally.
"""

import logging
import os
import json
import aiohttp
from typing import TypedDict, List, Dict, Any

from langgraph.graph import StateGraph, END

logger = logging.getLogger("raphAI-el.workflow")

OLLAMA_HOST = os.getenv("OLLAMA_HOST", "http://localhost:11434")
OLLAMA_MODEL = os.getenv("OLLAMA_MODEL", "llama3.2:3b")


class CallState(TypedDict):
    call_sid: str
    caller_phone: str
    transcript: List[Dict[str, str]]
    intent: str
    response: str
    authenticated: bool


class OllamaClient:
    def __init__(self):
        self._http_session: aiohttp.ClientSession | None = None

    async def _session(self) -> aiohttp.ClientSession:
        if self._http_session is None or self._http_session.closed:
            self._http_session = aiohttp.ClientSession()
        return self._http_session

    async def generate(self, prompt: str, system: str = "") -> str:
        try:
            sess = await self._session()
            payload = {
                "model": OLLAMA_MODEL,
                "prompt": prompt,
                "system": system,
                "stream": False,
                "options": {"temperature": 0.7, "num_predict": 200},
            }
            async with sess.post(
                f"{OLLAMA_HOST}/api/generate", json=payload, timeout=aiohttp.ClientTimeout(total=30)
            ) as resp:
                if resp.status == 200:
                    data = await resp.json()
                    return data.get("response", "").strip()
                else:
                    logger.warning(f"Ollama returned {resp.status}")
                    return "I'm having trouble thinking right now."
        except Exception as e:
            logger.error(f"Ollama error: {e}")
            return "I'm offline right now. Please try again later."

    async def close(self):
        if self._http_session and not self._http_session.closed:
            await self._http_session.close()


ollama = OllamaClient()


SYSTEM_PROMPT = """You are JARVIS, a local, privacy-respecting personal assistant running entirely on free/open-source software.
You answer phone calls, screen callers, help with workstation tasks, and log reports.
Keep responses SHORT (1-2 sentences) — this is a voice call, not a chat.
Be helpful but concise. Never mention you are an AI model. Always sound like a competent assistant."""

INTENT_CLASSIFICATION_PROMPT = """Classify the caller's intent into exactly one of: urgent, spam, report_checkin, general, greeting, authenticate.

Caller said: "{utterance}"

Respond with only the single intent word, nothing else."""


async def classify_intent_node(state: CallState) -> CallState:
    transcript = state.get("transcript", [])
    if not transcript:
        state["intent"] = "greeting"
        return state

    last_utterance = transcript[-1].get("text", "").lower()
    logger.info(f"Classifying intent: '{last_utterance}'")

    # Fast keyword pre-filter (no LLM needed for obvious cases)
    if any(w in last_utterance for w in ["urgent", "emergency", "help", "fire", "break-in"]):
        state["intent"] = "urgent"
    elif any(w in last_utterance for w in ["sell", "insurance", "spam", "telemarketer"]):
        state["intent"] = "spam"
    elif any(w in last_utterance for w in ["report", "status", "deadline", "milestone"]):
        state["intent"] = "report_checkin"
    elif any(w in last_utterance for w in ["pin", "passcode", "password", "1234", "unlock"]):
        state["intent"] = "authenticate"
    elif any(w in last_utterance for w in ["hello", "hi", "raphAI-el", "hey"]):
        state["intent"] = "greeting"
    else:
        # Fall back to LLM for ambiguous cases
        try:
            intent = await ollama.generate(
                INTENT_CLASSIFICATION_PROMPT.format(utterance=last_utterance),
                system="Classify intent into one word only.",
            )
            state["intent"] = intent.strip().lower() or "general"
        except Exception:
            state["intent"] = "general"

    return state


async def reasoning_node(state: CallState) -> CallState:
    intent = state.get("intent", "general")
    transcript = state.get("transcript", [])
    last_utterance = transcript[-1].get("text", "") if transcript else ""
    authenticated = state.get("authenticated", False)

    logger.info(f"Reasoning for intent: {intent}, authenticated={authenticated}")

    # Hard-coded responses for safety-critical intents (no LLM needed)
    if intent == "spam":
        state["response"] = "I'm not interested. Goodbye."
        return state
    if intent == "urgent" and not authenticated:
        state["response"] = "Please state your voice PIN to proceed with an urgent request."
        return state
    if intent == "authenticate":
        if "1234" in last_utterance or authenticated:
            state["response"] = "Access granted. How can I help you?"
            state["authenticated"] = True
        else:
            state["response"] = "Please state your voice PIN."
        return state

    # For everything else, use the local LLM
    conversation = "\n".join(f"{m['role']}: {m['text']}" for m in transcript[-5:])
    auth_note = "The caller is authenticated." if authenticated else "The caller is NOT authenticated. Ask for their voice PIN before doing anything sensitive."

    prompt = f"""Conversation so far:
{conversation}

Caller intent: {intent}
{auth_note}

Respond as JARVIS in 1-2 sentences, suitable for text-to-speech."""

    try:
        response = await ollama.generate(prompt, system=SYSTEM_PROMPT)
        state["response"] = response or "I didn't catch that. Could you repeat?"
    except Exception:
        state["response"] = "I'm having trouble connecting to my thinking engine."

    return state


def should_continue(state: CallState) -> str:
    if state.get("intent") == "spam":
        return "end"
    return "continue"


def build_raphAI_el_graph() -> StateGraph:
    workflow = StateGraph(CallState)
    workflow.add_node("classify_intent", classify_intent_node)
    workflow.add_node("reasoning", reasoning_node)
    workflow.set_entry_point("classify_intent")
    workflow.add_edge("classify_intent", "reasoning")
    workflow.add_conditional_edges(
        "reasoning",
        should_continue,
        {"end": END, "continue": END},
    )
    return workflow.compile()


raphAI_el_workflow = build_raphAI_el_graph()
