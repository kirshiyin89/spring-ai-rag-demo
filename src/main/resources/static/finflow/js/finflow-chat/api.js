/*
 * HTTP client for the FinFlow chat, used by the employee site.
 *
 * Every request is authenticated: the browser sends the session cookie (same origin), and
 * POST requests carry the CSRF token. If the session has ended, the visitor is sent to the
 * login page.
 */

const REQUEST_TIMEOUT_MS = 30000;
// A streamed answer can take longer in total than a single JSON reply, so it gets more time.
const STREAM_TIMEOUT_MS = 60000;
const LOGIN_PATH = "/login";

export class ChatError extends Error {
  constructor(message) {
    super(message);
    this.name = "ChatError";
  }
}

/**
 * Thrown when the streaming route cannot be used at all (network error, server error,
 * no stream support). The widget reacts by asking again on the plain route.
 */
export class StreamUnavailableError extends Error {
  constructor(message) {
    super(message);
    this.name = "StreamUnavailableError";
  }
}

/** Sends the visitor to the login page when the session has ended. */
function redirectToLogin() {
  window.location.assign(LOGIN_PATH);
}

/** Fetches a fresh CSRF token. The header name comes from the server, so it can change. */
async function fetchCsrf(apiBase) {
  const response = await fetch(`${apiBase}/api/chat/csrf`, {
    credentials: "same-origin",
    headers: { Accept: "application/json" },
  });

  if (response.status === 401 || response.status === 403) {
    redirectToLogin();
    throw new ChatError("Your session has ended. Please sign in again.");
  }

  if (!response.ok) {
    throw new StreamUnavailableError(`csrf status ${response.status}`);
  }

  return response.json();
}

/**
 * Sends one question on the plain route and resolves with the answer text.
 *
 * @param {{apiBase: string, conversationId: string, question: string, mode?: string}} options
 * @returns {Promise<string>}
 * @throws {ChatError} with a message that is safe to show to the employee
 */
export async function sendMessage({ apiBase, conversationId, question, mode }) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  try {
    // The question goes in the body, not the URL, and POST needs the CSRF token.
    const csrf = await fetchCsrf(apiBase);
    const response = await fetch(`${apiBase}/api/chat/rag`, {
      method: "POST",
      headers: {
        Accept: "text/plain",
        "Content-Type": "application/json",
        [csrf.headerName]: csrf.token,
      },
      body: JSON.stringify({ conversationId, question, mode }),
      credentials: "same-origin",
      signal: controller.signal,
    });

    if (response.status === 401 || response.status === 403) {
      redirectToLogin();
      throw new ChatError("Your session has ended. Please sign in again.");
    }

    if (response.status === 400) {
      throw new ChatError("Please enter a question of up to 500 characters.");
    }

    if (!response.ok) {
      throw new ChatError("Sorry, something went wrong. Please try again.");
    }

    return await response.text();
  } catch (error) {
    if (error instanceof ChatError) {
      throw error;
    }

    if (error.name === "AbortError") {
      throw new ChatError("The assistant is taking too long to reply. Please try again.");
    }

    throw new ChatError("I can't reach the assistant right now. Please try again later.");
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Sends one question to the streaming route. `onToken` is called with each piece of text as
 * it arrives. Resolves when the server sends its `done` event.
 *
 * The server answers with Server-Sent Events:
 *   event:token  data:{"text":"..."}   one piece of the answer
 *   event:done   data:{"text":""}      the answer is complete
 *   event:draft  data:{"text":"","draftId":"..."}   a ticket draft awaits approval
 *   event:error  data:{"text":"..."}   the answer failed; the text is safe to show
 *
 * @param {{apiBase: string, conversationId: string, question: string, mode?: string,
 *          onToken: (text: string) => void, onDraft?: (draftId: string) => void}} options
 * @returns {Promise<void>}
 * @throws {ChatError} for a message to show, or {@link StreamUnavailableError} when the
 *         caller should try the plain route instead
 */
export async function streamMessage({
  apiBase,
  conversationId,
  question,
  mode,
  onToken,
  onDraft,
}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), STREAM_TIMEOUT_MS);
  let reader = null;

  try {
    const csrf = await fetchCsrf(apiBase);
    let response = await postStream(apiBase, csrf, { conversationId, question, mode },
      controller.signal);

    // A token can go stale after a login in another tab. Fetch a fresh one and try once more.
    if (response.status === 403) {
      const fresh = await fetchCsrf(apiBase);
      response = await postStream(apiBase, fresh, { conversationId, question, mode },
        controller.signal);
    }

    if (response.status === 401 || response.status === 403) {
      redirectToLogin();
      throw new ChatError("Your session has ended. Please sign in again.");
    }

    if (response.status === 429) {
      throw new ChatError("You are asking questions very quickly. Please wait a minute and try again.");
    }

    if (response.status === 400) {
      throw new ChatError("Please enter a question of up to 500 characters.");
    }

    if (!response.ok || !response.body) {
      throw new StreamUnavailableError(`stream status ${response.status}`);
    }

    reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";

    while (true) {
      const { value, done } = await reader.read();

      if (done) {
        break;
      }

      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, "\n");

      let boundary = buffer.indexOf("\n\n");

      while (boundary !== -1) {
        const block = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        boundary = buffer.indexOf("\n\n");

        const event = parseEventBlock(block);

        if (!event) {
          continue;
        }

        if (event.name === "token") {
          onToken(event.data.text);
        } else if (event.name === "draft") {
          onDraft?.(event.data.draftId);
        } else if (event.name === "done") {
          return;
        } else if (event.name === "error") {
          throw new ChatError(event.data.text);
        }
      }
    }

    // The server closed the stream without sending "done", so the answer is incomplete.
    throw new ChatError("The answer was cut off. Please try again.");
  } catch (error) {
    if (error instanceof ChatError || error instanceof StreamUnavailableError) {
      throw error;
    }

    if (error.name === "AbortError") {
      throw new ChatError("The assistant is taking too long to reply. Please try again.");
    }

    throw new ChatError("The connection was interrupted. Please try again.");
  } finally {
    clearTimeout(timer);
    // Closes the connection if we stopped early (for example after an error event).
    reader?.cancel().catch(() => {});
  }
}

async function postStream(apiBase, csrf, payload, signal) {
  return fetch(`${apiBase}/api/chat/stream`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "text/event-stream",
      [csrf.headerName]: csrf.token,
    },
    body: JSON.stringify(payload),
    credentials: "same-origin",
    signal,
  });
}

/**
 * Sends a multipart form and resolves with the plain-text reply. A stale CSRF token is refreshed
 * once. Server messages for bad input (HTTP 400) are plain text and are shown as they are.
 */
async function postForm(apiBase, path, form, timeoutMs) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);

  try {
    let response = await sendForm(apiBase, path, form, await fetchCsrf(apiBase), controller.signal);

    if (response.status === 403) {
      response = await sendForm(apiBase, path, form, await fetchCsrf(apiBase), controller.signal);
    }

    if (response.status === 401 || response.status === 403) {
      redirectToLogin();
      throw new ChatError("Your session has ended. Please sign in again.");
    }

    if (!response.ok) {
      const message = await response.text();
      if (response.status === 400 && message && message.length < 200 && !message.startsWith("{")) {
        throw new ChatError(message);
      }
      throw new ChatError("Sorry, that did not work. Please try again.");
    }

    return await response.text();
  } catch (error) {
    if (error instanceof ChatError) {
      throw error;
    }

    if (error.name === "AbortError") {
      throw new ChatError("That took too long. Please try again.");
    }

    throw new ChatError("I can't reach the assistant right now. Please try again later.");
  } finally {
    clearTimeout(timer);
  }
}

function sendForm(apiBase, path, form, csrf, signal) {
  return fetch(`${apiBase}${path}`, {
    method: "POST",
    headers: { Accept: "text/plain", [csrf.headerName]: csrf.token },
    body: form,
    credentials: "same-origin",
    signal,
  });
}

/**
 * Turns a recorded voice question into text. The widget puts the text into the input so the
 * employee can check it before sending, the same as the staff chat.
 *
 * @param {{apiBase: string, audio: Blob}} options
 * @returns {Promise<string>}
 */
export function transcribeAudio({ apiBase, audio }) {
  const form = new FormData();
  form.append("audio", audio, "recording.webm");
  return postForm(apiBase, "/api/voice/transcribe", form, STREAM_TIMEOUT_MS);
}

/**
 * Asks the assistant about a screenshot. The server accepts PNG and JPEG up to 5 MB.
 *
 * @param {{apiBase: string, conversationId: string, image: File, question?: string}} options
 * @returns {Promise<string>}
 */
export function analyzeImage({ apiBase, conversationId, image, question }) {
  const form = new FormData();
  form.append("image", image, image.name);
  form.append("conversationId", conversationId);
  if (question) {
    form.append("question", question);
  }
  return postForm(apiBase, "/api/images/analyze", form, STREAM_TIMEOUT_MS);
}

/**
 * Parses one SSE block into {name, data}. Returns null for comments and blocks with no data.
 * The data is JSON, so a newline inside the answer text stays inside the JSON string.
 */
function parseEventBlock(block) {
  let name = "message";
  const dataLines = [];

  for (const line of block.split("\n")) {
    if (line.startsWith(":")) {
      continue;
    }

    const colon = line.indexOf(":");
    const field = colon === -1 ? line : line.slice(0, colon);
    const value = colon === -1 ? "" : line.slice(colon + 1).replace(/^ /, "");

    if (field === "event") {
      name = value;
    } else if (field === "data") {
      dataLines.push(value);
    }
  }

  if (dataLines.length === 0) {
    return null;
  }

  try {
    return { name, data: JSON.parse(dataLines.join("\n")) };
  } catch {
    throw new ChatError("Sorry, I could not read the reply. Please try again.");
  }
}
