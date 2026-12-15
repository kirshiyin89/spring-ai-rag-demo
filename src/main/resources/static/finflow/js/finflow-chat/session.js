/*
 * Conversation state for the chat widget, kept in sessionStorage.
 *
 * sessionStorage survives page navigation within the same tab, so the
 * conversation continues across the static pages. It is cleared when the tab
 * closes. Every storage call is wrapped, because some browsers block storage.
 */

const CONVERSATION_KEY = "finflow-chat:conversation-id";
const TRANSCRIPT_KEY = "finflow-chat:transcript";
const MODE_KEY = "finflow-chat:mode";
const MODES = ["DOCS", "SUPPORT"];
const MAX_STORED_MESSAGES = 50;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function readItem(key) {
  try {
    return window.sessionStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeItem(key, value) {
  try {
    window.sessionStorage.setItem(key, value);
  } catch {
    // Storage is unavailable. The chat still works for this page view.
  }
}

function removeItem(key) {
  try {
    window.sessionStorage.removeItem(key);
  } catch {
    // Nothing to clean up if storage is unavailable.
  }
}

function newUuid() {
  if (globalThis.crypto?.randomUUID) {
    return crypto.randomUUID();
  }

  // Fallback for browsers without randomUUID (for example, older Safari).
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = [...bytes].map((byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/**
 * Each mode is its own conversation: its own id (which the server uses for memory and drafts)
 * and its own saved messages. Unknown modes fall back to DOCS.
 */
function scopeOf(mode) {
  return MODES.includes(mode) ? mode : "DOCS";
}

/** Returns the current conversation id for a mode, creating one if needed. */
export function getConversationId(mode = "DOCS") {
  const key = `${CONVERSATION_KEY}:${scopeOf(mode)}`;
  const stored = readItem(key);

  if (stored && UUID_PATTERN.test(stored)) {
    return stored;
  }

  const id = newUuid();
  writeItem(key, id);
  return id;
}

/** Returns the saved messages of a mode as [{role: "user" | "assistant", text: string}]. */
export function loadTranscript(mode = "DOCS") {
  const raw = readItem(`${TRANSCRIPT_KEY}:${scopeOf(mode)}`);

  if (!raw) {
    return [];
  }

  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter(isStoredMessage) : [];
  } catch {
    return [];
  }
}

export function saveTranscript(messages, mode = "DOCS") {
  writeItem(`${TRANSCRIPT_KEY}:${scopeOf(mode)}`,
    JSON.stringify(messages.slice(-MAX_STORED_MESSAGES)));
}

/** Returns the chat mode last chosen in this tab: "DOCS" (the default) or "SUPPORT". */
export function getMode() {
  const stored = readItem(MODE_KEY);
  return MODES.includes(stored) ? stored : "DOCS";
}

export function saveMode(mode) {
  if (MODES.includes(mode)) {
    writeItem(MODE_KEY, mode);
  }
}

/** Clears the saved messages of a mode and starts a new conversation id for it. */
export function resetConversation(mode = "DOCS") {
  const scope = scopeOf(mode);
  removeItem(`${TRANSCRIPT_KEY}:${scope}`);
  const id = newUuid();
  writeItem(`${CONVERSATION_KEY}:${scope}`, id);
  return id;
}

function isStoredMessage(item) {
  return (
    item !== null &&
    typeof item === "object" &&
    (item.role === "user" || item.role === "assistant") &&
    typeof item.text === "string"
  );
}
