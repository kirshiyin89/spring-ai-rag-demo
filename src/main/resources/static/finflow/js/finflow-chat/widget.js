/*
 * FinFlow chat widget: a floating launcher and a chat panel.
 *
 * The widget is a custom element with a Shadow DOM, so its styles and markup cannot clash with
 * the site's own classes. It is appended to <body>, outside <main>, so the crawler never indexes it.
 *
 * Besides typed questions it offers two tools, the same as the staff chat:
 *   - a screenshot (PNG or JPEG) that is analysed together with the question;
 *   - a voice question, transcribed into the input so the employee can check it before sending.
 */
import {
  ChatError,
  StreamUnavailableError,
  analyzeImage,
  sendMessage,
  streamMessage,
  transcribeAudio,
} from "./api.js";
import {
  getConversationId,
  getMode,
  loadTranscript,
  resetConversation,
  saveMode,
  saveTranscript,
} from "./session.js";
import { renderText } from "./render.js";

const TAG_NAME = "finflow-chat";
const MAX_QUESTION_LENGTH = 500;
const MAX_IMAGE_BYTES = 5 * 1024 * 1024;
const IMAGE_TYPES = ["image/png", "image/jpeg"];
const SCREENSHOT_TAG = "Screenshot attached";

// The two things the assistant can do. The mode is sent with every question, so the server
// routes it: DOCS answers from the documents, SUPPORT starts an IT intake (level 1).
const MODES = {
  DOCS: {
    status: "Online · internal documents",
    placeholder: "Type a question",
    welcome:
      "Hi, I'm the FinFlow assistant. Ask me about equipment, access, onboarding or company information. I answer from FinFlow's internal documents. For a technical problem, choose IT support above.",
    suggestions: [
      "How do I request a laptop?",
      "How do I get GitLab access?",
      "How do I connect to the VPN?",
    ],
  },
  SUPPORT: {
    status: "Online · IT support, level 1",
    placeholder: "Describe the problem",
    welcome:
      "Hi, I'm the FinFlow IT support assistant. Tell me what is not working. I'll ask a few questions, and if a ticket is needed I'll show you the draft. Nothing is created until you approve it.",
    suggestions: [
      "My laptop won't start",
      "I need access to a system",
      "The VPN keeps disconnecting",
    ],
  },
};

// Static markup only. Visitor and model text is never written into this string.
const MARKUP = `
  <button class="launcher" type="button" aria-expanded="false" aria-controls="panel">
    <span class="launcher-icon" aria-hidden="true">
      <svg viewBox="0 0 24 24"><path d="M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7a2.5 2.5 0 0 1-2.5 2.5H11l-4.6 3.6c-.5.4-1.4.1-1.4-.6V16.5A2.5 2.5 0 0 1 4 14z"/></svg>
    </span>
    <span class="launcher-text">Ask FinFlow</span>
  </button>
  <section class="panel" id="panel" role="dialog" aria-labelledby="title" hidden>
    <header class="panel-header">
      <span class="bot-avatar" aria-hidden="true">FF</span>
      <div class="titles">
        <h2 id="title">FinFlow Assistant</h2>
        <p class="status"><span class="status-dot" aria-hidden="true"></span><span class="status-text">Online · internal documents</span></p>
      </div>
      <div class="header-actions">
        <button type="button" class="icon-button" data-action="reset" aria-label="Start a new chat" title="New chat">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14"/></svg>
        </button>
        <button type="button" class="icon-button" data-action="close" aria-label="Close chat" title="Close">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6L6 18"/></svg>
        </button>
      </div>
    </header>
    <div class="modes" role="group" aria-label="What do you need?">
      <button type="button" class="mode-button" data-mode="DOCS" aria-pressed="true">Ask the docs</button>
      <button type="button" class="mode-button" data-mode="SUPPORT" aria-pressed="false">IT support</button>
    </div>
    <div class="log" role="log" aria-live="polite"></div>
    <div class="suggestions"></div>
    <div class="attachment" hidden>
      <img class="attachment-thumb" alt="Selected screenshot">
      <span class="attachment-name"></span>
      <button type="button" class="icon-button attachment-remove" data-action="remove-image" aria-label="Remove screenshot" title="Remove">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6L6 18"/></svg>
      </button>
    </div>
    <p class="recording-status" hidden></p>
    <form class="composer">
      <div class="tools">
        <button type="button" class="tool-button" data-action="attach" aria-label="Attach a screenshot (PNG or JPEG)" title="Attach screenshot">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20 11.5l-7.8 7.8a5 5 0 0 1-7.1-7.1l8.5-8.5a3.3 3.3 0 0 1 4.7 4.7l-8.5 8.5a1.7 1.7 0 0 1-2.4-2.4l7.8-7.8"/></svg>
        </button>
        <button type="button" class="tool-button" data-action="mic" aria-label="Ask by voice" aria-pressed="false" title="Ask by voice">
          <svg viewBox="0 0 24 24" aria-hidden="true"><rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/></svg>
        </button>
      </div>
      <label class="visually-hidden" for="question">Your question</label>
      <textarea id="question" rows="1" maxlength="${MAX_QUESTION_LENGTH}"
        placeholder="Type a question"></textarea>
      <button type="submit" class="send" aria-label="Send question">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 12l16-8-6 16-2.5-6.5z"/></svg>
      </button>
      <input class="image-input" type="file" accept="image/png,image/jpeg" hidden>
    </form>
    <p class="disclaimer">Answers come from FinFlow documents. Conversations stay in this browser.</p>
  </section>
`;

/** A button for the draft actions. The label is fixed text, never model output. */
function draftButton(label, variant, onClick) {
  const button = document.createElement("button");
  button.type = "button";
  button.className = variant;
  button.textContent = label;
  button.addEventListener("click", onClick);
  return button;
}

/** Three animated dots shown while the answer has not started yet. */
function typingIndicator() {
  const wrap = document.createElement("span");
  wrap.className = "typing";
  wrap.setAttribute("aria-label", "Assistant is typing");
  for (let i = 0; i < 3; i += 1) {
    wrap.append(document.createElement("i"));
  }
  return wrap;
}

// Feature detection for voice input. Some browsers only offer recording over HTTPS or localhost.
function voiceSupported() {
  return Boolean(navigator.mediaDevices?.getUserMedia) && typeof MediaRecorder !== "undefined";
}

const STYLESHEET_PATH = "widget.css"; // widget.css sits next to this module.

class FinflowChat extends HTMLElement {
  #apiBase = "";
  #cssUrl = "";
  #root = null;
  #messages = [];
  #conversationId = null;
  #mode = "DOCS";
  #busy = false;

  // Screenshot waiting to be sent, and its preview URL (revoked when the preview is cleared).
  #image = null;
  #imagePreviewUrl = null;

  // Voice recording state.
  #recorder = null;
  #recordingStream = null;
  #recordedChunks = [];

  // Elements inside the shadow root.
  #launcher = null;
  #panel = null;
  #log = null;
  #suggestions = null;
  #attachment = null;
  #attachmentThumb = null;
  #attachmentName = null;
  #recordingStatus = null;
  #form = null;
  #input = null;
  #sendButton = null;
  #attachButton = null;
  #micButton = null;
  #imageInput = null;
  #modeButtons = [];
  #status = null;

  /** Sets the backend base URL and stylesheet URL. Call before adding to the page. */
  configure({ apiBase, cssUrl }) {
    this.#apiBase = apiBase.replace(/\/+$/, "");
    this.#cssUrl = cssUrl;
  }

  connectedCallback() {
    if (this.#root) {
      return;
    }

    this.#root = this.attachShadow({ mode: "open" });

    const stylesheet = document.createElement("link");
    stylesheet.rel = "stylesheet";
    stylesheet.href = this.#cssUrl;

    const template = document.createElement("template");
    template.innerHTML = MARKUP;

    this.#root.append(stylesheet, template.content.cloneNode(true));
    this.#queryElements();
    this.#bindEvents();

    if (!voiceSupported()) {
      this.#micButton.disabled = true;
      this.#micButton.title = "Voice questions are not supported in this browser";
    }

    this.#mode = getMode();
    this.#loadConversation();
    this.#applyMode();
    this.#renderLog();
  }

  #queryElements() {
    const root = this.#root;
    this.#launcher = root.querySelector(".launcher");
    this.#panel = root.querySelector(".panel");
    this.#log = root.querySelector(".log");
    this.#suggestions = root.querySelector(".suggestions");
    this.#attachment = root.querySelector(".attachment");
    this.#attachmentThumb = root.querySelector(".attachment-thumb");
    this.#attachmentName = root.querySelector(".attachment-name");
    this.#recordingStatus = root.querySelector(".recording-status");
    this.#form = root.querySelector(".composer");
    this.#input = root.querySelector("#question");
    this.#sendButton = root.querySelector(".send");
    this.#attachButton = root.querySelector('[data-action="attach"]');
    this.#micButton = root.querySelector('[data-action="mic"]');
    this.#imageInput = root.querySelector(".image-input");
    this.#modeButtons = [...root.querySelectorAll(".mode-button")];
    this.#status = root.querySelector(".status-text");
  }

  #bindEvents() {
    this.#launcher.addEventListener("click", () => this.#open());

    this.#panel.addEventListener("keydown", (event) => {
      if (event.key === "Escape") {
        event.preventDefault();
        this.#close();
      }
    });

    this.#panel.querySelector('[data-action="close"]')
      .addEventListener("click", () => this.#close());

    this.#panel.querySelector('[data-action="reset"]')
      .addEventListener("click", () => this.#resetConversation());

    this.#panel.querySelector('[data-action="remove-image"]')
      .addEventListener("click", () => this.#clearImage());

    for (const button of this.#modeButtons) {
      button.addEventListener("click", () => this.#setMode(button.dataset.mode));
    }

    this.#attachButton.addEventListener("click", () => this.#imageInput.click());
    this.#micButton.addEventListener("click", () => this.#toggleRecording());

    this.#imageInput.addEventListener("change", () => {
      const file = this.#imageInput.files[0];
      this.#imageInput.value = "";
      if (file) {
        this.#chooseImage(file);
      }
    });

    this.#form.addEventListener("submit", (event) => {
      event.preventDefault();
      this.#send(this.#input.value);
    });

    this.#input.addEventListener("keydown", (event) => {
      // Enter sends the question. Shift+Enter inserts a new line.
      if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        this.#form.requestSubmit();
      }
    });
  }

  #open() {
    this.#panel.hidden = false;
    this.#launcher.hidden = true;
    this.#launcher.setAttribute("aria-expanded", "true");
    this.#scrollLogToEnd();
    this.#input.focus();
  }

  #close() {
    this.#stopRecording();
    this.#panel.hidden = true;
    this.#launcher.hidden = false;
    this.#launcher.setAttribute("aria-expanded", "false");
    this.#launcher.focus();
  }

  #resetConversation() {
    if (this.#busy) {
      return;
    }

    this.#clearImage();
    this.#conversationId = resetConversation(this.#mode);
    this.#messages = [];
    this.#renderLog();
    this.#input.focus();
  }

  // ------------------------------------------------------------ sending

  async #send(rawText) {
    const question = rawText.trim();

    if (this.#busy || (!question && !this.#image)) {
      return;
    }

    if (this.#image) {
      await this.#sendImage(question);
      return;
    }

    this.#clearDraftActions();
    this.#setBusy(true);
    this.#input.value = "";
    this.#addMessage("user", question);

    const pending = this.#appendBubble("assistant", "", ["pending"]);
    pending.querySelector(".body").replaceChildren(typingIndicator());
    // The bubble that fills in while the answer streams. It is created on the first token.
    let live = null;
    let answer = "";

    const showToken = (token) => {
      if (!live) {
        pending.remove();
        this.#suggestions.replaceChildren();
        live = this.#appendBubble("assistant", "");
      }

      answer += token;
      renderText(live.querySelector(".body"), answer);
      this.#scrollLogToEnd();
    };

    try {
      try {
        await streamMessage({
          apiBase: this.#apiBase,
          conversationId: this.#conversationId,
          question,
          mode: this.#mode,
          onToken: showToken,
          onDraft: (draftId) => this.#showDraftActions(draftId),
        });
      } catch (error) {
        // Streaming is not reachable and no text arrived yet: ask on the plain JSON route.
        if (!(error instanceof StreamUnavailableError) || live) {
          throw error;
        }

        answer = await sendMessage({
          apiBase: this.#apiBase,
          conversationId: this.#conversationId,
          question,
          mode: this.#mode,
        });
      }

      if (live) {
        // The streamed bubble is already on screen; only the transcript needs the full text.
        this.#messages.push({ role: "assistant", text: answer });
        this.#persist();
      } else {
        pending.remove();
        this.#addMessage("assistant", answer);
      }
    } catch (error) {
      // A partial answer is removed, so it is never saved or left looking complete.
      live?.remove();
      pending.remove();
      // Errors are shown but not saved, so they do not reappear after navigation.
      this.#appendBubble("error", error instanceof ChatError ? error.message : String(error));
    } finally {
      this.#setBusy(false);
      this.#input.focus();
    }
  }

  /** Sends the attached screenshot with the question. The answer comes back in one piece. */
  async #sendImage(question) {
    const image = this.#image;
    const text = question || "Please analyze this screenshot.";

    this.#setBusy(true);
    this.#input.value = "";

    // The screenshot is shown in the chat for this session only. It is not kept in the saved transcript.
    const previewUrl = URL.createObjectURL(image);
    const bubble = this.#appendBubble("user", text, [], SCREENSHOT_TAG);
    const thumb = document.createElement("img");
    thumb.className = "chat-image";
    thumb.alt = "Screenshot you sent";
    thumb.src = previewUrl;
    thumb.addEventListener("load", () => URL.revokeObjectURL(previewUrl), { once: true });
    bubble.querySelector(".body").before(thumb);
    this.#messages.push({ role: "user", text, attachment: "screenshot" });
    this.#persist();

    this.#clearImage();
    const pending = this.#appendBubble("assistant", "", ["pending"]);
    pending.querySelector(".body").replaceChildren(typingIndicator());

    try {
      const answer = await analyzeImage({
        apiBase: this.#apiBase,
        conversationId: this.#conversationId,
        image,
        question,
      });
      pending.remove();
      this.#addMessage("assistant", answer);
    } catch (error) {
      pending.remove();
      this.#appendBubble("error", error instanceof ChatError ? error.message : String(error));
    } finally {
      this.#setBusy(false);
      this.#input.focus();
    }
  }

  // ------------------------------------------------------------ screenshots

  #chooseImage(file) {
    if (!IMAGE_TYPES.includes(file.type)) {
      this.#appendBubble("error", "Only PNG and JPEG screenshots are supported.");
      return;
    }

    if (file.size > MAX_IMAGE_BYTES) {
      this.#appendBubble("error", "The screenshot must be 5 MB or smaller.");
      return;
    }

    this.#clearImage();
    this.#image = file;
    this.#imagePreviewUrl = URL.createObjectURL(file);
    this.#attachmentThumb.src = this.#imagePreviewUrl;
    this.#attachmentName.textContent = file.name;
    this.#attachment.hidden = false;
    this.#input.focus();
  }

  #clearImage() {
    if (this.#imagePreviewUrl) {
      URL.revokeObjectURL(this.#imagePreviewUrl);
    }
    this.#imagePreviewUrl = null;
    this.#image = null;
    this.#attachmentThumb.removeAttribute("src");
    this.#attachmentName.textContent = "";
    this.#attachment.hidden = true;
  }

  // ------------------------------------------------------------ voice

  #toggleRecording() {
    if (this.#recorder) {
      this.#stopRecording();
    } else {
      this.#startRecording();
    }
  }

  async #startRecording() {
    if (this.#busy) {
      return;
    }

    let stream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch {
      this.#appendBubble("error", "I could not use your microphone. Check the browser permission and try again.");
      return;
    }

    const mimeType = MediaRecorder.isTypeSupported("audio/webm;codecs=opus")
      ? "audio/webm;codecs=opus"
      : "audio/webm";

    this.#recordedChunks = [];
    this.#recordingStream = stream;
    this.#recorder = new MediaRecorder(stream, { mimeType });

    this.#recorder.addEventListener("dataavailable", (event) => {
      if (event.data.size > 0) {
        this.#recordedChunks.push(event.data);
      }
    });

    this.#recorder.addEventListener("stop", () => {
      const audio = new Blob(this.#recordedChunks, { type: mimeType });
      this.#releaseMicrophone();
      this.#transcribe(audio);
    });

    this.#recorder.start();
    this.#micButton.classList.add("recording");
    this.#micButton.setAttribute("aria-pressed", "true");
    this.#micButton.setAttribute("aria-label", "Stop recording");
    this.#showRecordingStatus("Recording. Press the microphone again to stop.");
  }

  #stopRecording() {
    if (!this.#recorder) {
      return;
    }
    const recorder = this.#recorder;
    this.#recorder = null;
    this.#micButton.classList.remove("recording");
    this.#micButton.setAttribute("aria-pressed", "false");
    this.#micButton.setAttribute("aria-label", "Ask by voice");
    if (recorder.state !== "inactive") {
      recorder.stop();
    } else {
      this.#releaseMicrophone();
    }
  }

  #releaseMicrophone() {
    this.#recordingStream?.getTracks().forEach((track) => track.stop());
    this.#recordingStream = null;
  }

  async #transcribe(audio) {
    if (audio.size === 0) {
      this.#showRecordingStatus("");
      return;
    }

    this.#setBusy(true);
    this.#showRecordingStatus("Transcribing your question…");

    try {
      const text = await transcribeAudio({ apiBase: this.#apiBase, audio });
      // The text goes into the box for review. The employee presses Send when it is right.
      const current = this.#input.value.trim();
      this.#input.value = current ? `${current} ${text}` : text;
      this.#input.focus();
    } catch (error) {
      this.#appendBubble("error", error instanceof ChatError ? error.message : String(error));
    } finally {
      this.#setBusy(false);
      this.#showRecordingStatus("");
    }
  }

  #showRecordingStatus(text) {
    this.#recordingStatus.textContent = text;
    this.#recordingStatus.hidden = text === "";
  }

  // ------------------------------------------------------------ modes

  #setMode(mode) {
    if (this.#busy || mode === this.#mode || !MODES[mode]) {
      return;
    }

    this.#mode = mode;
    saveMode(mode);
    this.#clearDraftActions();
    this.#loadConversation();
    this.#applyMode();
    this.#renderLog();
    this.#input.focus();
  }

  /** Loads the conversation and saved messages of the current mode. */
  #loadConversation() {
    this.#conversationId = getConversationId(this.#mode);
    this.#messages = loadTranscript(this.#mode);
  }

  #persist() {
    saveTranscript(this.#messages, this.#mode);
  }

  /** Updates the mode buttons, the status line and the input hint. */
  #applyMode() {
    const config = MODES[this.#mode];

    for (const button of this.#modeButtons) {
      button.setAttribute("aria-pressed", String(button.dataset.mode === this.#mode));
    }

    this.#status.textContent = config.status;
    this.#input.placeholder = config.placeholder;
  }

  // ------------------------------------------------------------ ticket approval

  /** Shows Create / Edit / Cancel under a draft. Each button sends the matching reply. */
  #showDraftActions(draftId) {
    this.#clearDraftActions();

    const actions = document.createElement("div");
    actions.className = "draft-actions";
    actions.dataset.draftId = draftId;
    actions.append(
      draftButton("Create ticket", "primary", () => this.#answerDraft("yes, create it")),
      draftButton("Edit draft", "", () => this.#askForDraftChange()),
      draftButton("Cancel", "", () => this.#answerDraft("cancel")),
    );

    this.#log.append(actions);
    this.#scrollLogToEnd();
  }

  /** Sends the reply as the employee's own message. The buttons go once a reply is sent. */
  #answerDraft(reply) {
    if (this.#busy) {
      return;
    }

    this.#clearDraftActions();
    this.#send(reply);
  }

  /** Asks what to change. The next message is treated as the edit, and the draft is updated. */
  #askForDraftChange() {
    if (this.#busy) {
      return;
    }

    this.#appendBubble("assistant",
      "Tell me what to change in the draft, and I'll update it. Nothing is created until you approve it.");
    this.#input.focus();
  }

  #clearDraftActions() {
    for (const node of this.#log.querySelectorAll(".draft-actions")) {
      node.remove();
    }
  }

  // ------------------------------------------------------------ view

  #setBusy(busy) {
    this.#busy = busy;
    this.#sendButton.disabled = busy;
    this.#attachButton.disabled = busy;
  }

  #addMessage(role, text, attachment = null) {
    const message = attachment ? { role, text, attachment } : { role, text };
    this.#messages.push(message);
    this.#persist();
    this.#suggestions.replaceChildren();
    return this.#appendBubble(role, text, [], attachment);
  }

  #renderLog() {
    this.#log.replaceChildren();

    if (this.#messages.length === 0) {
      this.#appendBubble("assistant", MODES[this.#mode].welcome);
      this.#renderSuggestions();
    } else {
      this.#suggestions.replaceChildren();
      for (const message of this.#messages) {
        this.#appendBubble(message.role, message.text, [], message.attachment);
      }
    }

    this.#scrollLogToEnd();
  }

  #renderSuggestions() {
    this.#suggestions.replaceChildren();

    for (const suggestion of MODES[this.#mode].suggestions) {
      const button = document.createElement("button");
      button.type = "button";
      button.textContent = suggestion;
      button.addEventListener("click", () => this.#send(suggestion));
      this.#suggestions.append(button);
    }
  }

  #appendBubble(role, text, extraClasses = [], attachment = null) {
    const bubble = document.createElement("div");
    bubble.className = ["msg", role, ...extraClasses].join(" ");

    if (attachment) {
      const tag = document.createElement("span");
      tag.className = "attachment-tag";
      tag.textContent = attachment;
      bubble.append(tag);
    }

    const body = document.createElement("div");
    body.className = "body";

    if (role === "assistant") {
      renderText(body, text);
    } else {
      body.textContent = text;
    }

    bubble.append(body);
    this.#log.append(bubble);
    this.#scrollLogToEnd();
    return bubble;
  }

  #scrollLogToEnd() {
    this.#log.scrollTop = this.#log.scrollHeight;
  }
}

/**
 * Creates the widget and adds it to the page. Does nothing if it already exists.
 *
 * @param {{apiBase: string, cssUrl?: string}} options
 */
export function mountFinflowChat({ apiBase, cssUrl }) {
  if (document.querySelector(TAG_NAME)) {
    return;
  }

  if (!customElements.get(TAG_NAME)) {
    customElements.define(TAG_NAME, FinflowChat);
  }

  const widget = document.createElement(TAG_NAME);
  widget.configure({
    apiBase,
    cssUrl: cssUrl || new URL(STYLESHEET_PATH, import.meta.url).href,
  });
  document.body.append(widget);
}
