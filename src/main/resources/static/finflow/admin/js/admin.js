/*
 * FinFlow admin console. Every value from the server (file names, prompts, the log) is written
 * with textContent, so nothing can inject markup into the page.
 */
(function () {
  "use strict";

  var MAX_PROMPT = 8000;
  var pendingFiles = [];
  var csrf = null;

  // ------------------------------------------------------------ helpers

  function $(id) { return document.getElementById(id); }

  function show(text, isError) {
    var box = $("message");
    box.textContent = text;
    box.className = "card " + (isError ? "error" : "notice");
    box.hidden = false;
    window.clearTimeout(show.timer);
    show.timer = window.setTimeout(function () { box.hidden = true; }, 6000);
  }

  function readError(response) {
    return response.json().then(function (body) {
      return body.error || ("Request failed (" + response.status + ")");
    }, function () {
      return "Request failed (" + response.status + ")";
    });
  }

  function loadCsrf() {
    return fetch("/api/chat/csrf", { credentials: "same-origin" })
      .then(function (response) { return response.json(); })
      .then(function (token) { csrf = token; return token; });
  }

  // Sends a request. Changes carry the CSRF token; a stale token is refreshed and retried once.
  function call(method, url, body, retried) {
    var headers = { Accept: "application/json" };
    var options = { method: method, credentials: "same-origin", headers: headers };

    if (method === "GET") {
      return send(url, options, method, body, retried);
    }

    var ready = csrf ? Promise.resolve(csrf) : loadCsrf();
    return ready.then(function (token) {
      headers[token.headerName] = token.token;
      if (body instanceof FormData) {
        options.body = body;
      } else if (body !== undefined) {
        headers["Content-Type"] = "application/json";
        options.body = JSON.stringify(body);
      }
      return send(url, options, method, body, retried);
    });
  }

  function send(url, options, method, body, retried) {
    return fetch(url, options).then(function (response) {
      if (response.status === 401) {
        window.location.assign("/login");
        throw new Error("Please sign in again.");
      }
      if (response.status === 403 && method !== "GET" && !retried) {
        csrf = null;
        return call(method, url, body, true);
      }
      if (!response.ok) {
        return readError(response).then(function (message) { throw new Error(message); });
      }
      if (response.status === 204) { return null; }
      var type = response.headers.get("Content-Type") || "";
      return type.indexOf("application/json") !== -1 ? response.json() : response.text();
    });
  }

  function cell(text) {
    var td = document.createElement("td");
    td.textContent = text;
    return td;
  }

  function formatDate(iso) {
    return iso ? new Date(iso).toLocaleString() : "";
  }

  function button(label, onClick) {
    var b = document.createElement("button");
    b.type = "button";
    b.textContent = label;
    b.addEventListener("click", onClick);
    return b;
  }

  // ------------------------------------------------------------ tabs

  var tabs = document.querySelectorAll("[role='tab']");

  tabs.forEach(function (tab) {
    tab.addEventListener("click", function () {
      var name = tab.getAttribute("data-tab");
      tabs.forEach(function (other) {
        other.setAttribute("aria-selected", other === tab ? "true" : "false");
      });
      ["documents", "prompts", "audit"].forEach(function (section) {
        $("tab-" + section).hidden = section !== name;
      });
      if (name === "documents") { loadDocuments(); }
      if (name === "prompts") { loadPrompts(); }
      if (name === "audit") { loadAudit(); }
    });
  });

  // ------------------------------------------------------------ documents

  function messageRow(tbody, colspan, text) {
    var tr = document.createElement("tr");
    var td = cell(text);
    td.colSpan = colspan;
    td.className = "muted";
    tr.appendChild(td);
    tbody.appendChild(tr);
  }

  function updateStats(rows) {
    var chunks = rows.reduce(function (sum, doc) { return sum + doc.chunks; }, 0);
    var pending = rows.filter(function (doc) { return !doc.upToDate; }).length;
    $("stat-documents").textContent = String(rows.length);
    $("stat-chunks").textContent = String(chunks);
    $("stat-pending").textContent = String(pending);
  }

  function renderDocuments(rows) {
    var body = $("documents-body");
    body.textContent = "";
    updateStats(rows);
    if (rows.length === 0) {
      messageRow(body, 7, "No documents yet. Upload Markdown files above.");
      return;
    }
    rows.forEach(function (doc) {
      var tr = document.createElement("tr");
      tr.appendChild(cell(doc.filename));
      tr.appendChild(cell(Math.max(1, Math.round(doc.sizeBytes / 1024)) + " KB"));
      tr.appendChild(cell(doc.uploadedBy));
      tr.appendChild(cell(formatDate(doc.uploadedAt)));
      tr.appendChild(cell(String(doc.chunks)));

      var status = cell(doc.upToDate ? "Loaded" : "Needs loading");
      status.className = doc.upToDate ? "status-ok" : "status-stale";
      tr.appendChild(status);

      var actions = document.createElement("td");
      var row = document.createElement("div");
      row.className = "row-actions";
      row.appendChild(button("View", function () { viewDocument(doc.filename); }));
      row.appendChild(button("Delete", function () { deleteDocument(doc.filename); }));
      actions.appendChild(row);
      tr.appendChild(actions);
      body.appendChild(tr);
    });
  }

  function loadDocuments() {
    call("GET", "/api/admin/documents")
      .then(renderDocuments)
      .catch(function (error) { show(error.message, true); });
  }

  // The document endpoint returns plain text, so this asks for text/plain. Asking for JSON
  // would get "406 Not Acceptable" from the server.
  function readText(url) {
    return fetch(url, { credentials: "same-origin", headers: { Accept: "text/plain" } })
      .then(function (response) {
        if (response.status === 401) {
          window.location.assign("/login");
          throw new Error("Please sign in again.");
        }
        if (!response.ok) {
          return readError(response).then(function (message) { throw new Error(message); });
        }
        return response.text();
      });
  }

  function viewDocument(filename) {
    readText("/api/admin/documents/" + encodeURIComponent(filename))
      .then(function (text) {
        $("document-view-title").textContent = filename;
        $("document-view-text").value = text;
        $("document-view").hidden = false;
      })
      .catch(function (error) { show(error.message, true); });
  }

  function deleteDocument(filename) {
    if (!window.confirm("Delete " + filename + " and remove its content from search?")) {
      return;
    }
    call("DELETE", "/api/admin/documents/" + encodeURIComponent(filename))
      .then(function () {
        show("Deleted " + filename + ". Search no longer uses it.");
        $("document-view").hidden = true;
        loadDocuments();
      })
      .catch(function (error) { show(error.message, true); });
  }

  function setPendingFiles(files) {
    pendingFiles = Array.prototype.filter.call(files, function (file) {
      return /\.md$/i.test(file.name);
    });
    $("upload-button").disabled = pendingFiles.length === 0;
    if (pendingFiles.length > 0) {
      show(pendingFiles.length + " file(s) ready: " + pendingFiles.map(function (f) { return f.name; }).join(", "));
    }
  }

  $("file-input").addEventListener("change", function (event) { setPendingFiles(event.target.files); });

  var dropzone = $("dropzone");
  dropzone.addEventListener("dragover", function (event) {
    event.preventDefault();
    dropzone.classList.add("over");
  });
  dropzone.addEventListener("dragleave", function () { dropzone.classList.remove("over"); });
  dropzone.addEventListener("drop", function (event) {
    event.preventDefault();
    dropzone.classList.remove("over");
    setPendingFiles(event.dataTransfer.files);
  });

  $("upload-button").addEventListener("click", function () {
    if (pendingFiles.length === 0) { return; }
    var form = new FormData();
    pendingFiles.forEach(function (file) { form.append("files", file, file.name); });

    call("POST", "/api/admin/documents", form)
      .then(function (results) {
        var rejected = results.filter(function (r) { return !r.saved; });
        if (rejected.length === 0) {
          show("Saved " + results.length + " file(s). Press Load into search to use them.");
        } else {
          show(rejected.map(function (r) { return r.filename + ": " + r.reason; }).join(" "), true);
        }
        pendingFiles = [];
        $("file-input").value = "";
        $("upload-button").disabled = true;
        loadDocuments();
      })
      .catch(function (error) { show(error.message, true); });
  });

  $("load-button").addEventListener("click", function () {
    $("load-button").disabled = true;
    call("POST", "/api/admin/documents/load")
      .then(function (result) {
        show("Loaded. Indexed " + result.indexed + ", updated " + result.updated + ", unchanged " + result.skipped + ".");
        loadDocuments();
      })
      .catch(function (error) { show(error.message, true); })
      .finally(function () { $("load-button").disabled = false; });
  });

  $("refresh-documents").addEventListener("click", loadDocuments);

  // ------------------------------------------------------------ prompts

  function updateCounters() {
    var system = $("system-prompt").value;
    var user = $("user-prompt").value;
    $("system-counter").textContent = system.length + " / " + MAX_PROMPT + " characters";
    $("user-counter").textContent = user.length + " / " + MAX_PROMPT + " characters";

    var missing = [];
    if (user.indexOf("{context}") === -1) { missing.push("{context}"); }
    if (user.indexOf("{query}") === -1) { missing.push("{query}"); }
    var warning = $("user-warning");
    warning.hidden = missing.length === 0;
    warning.textContent = missing.length === 0 ? "" : "The user prompt is missing " + missing.join(" and ") + ".";
  }

  function loadPrompts() {
    call("GET", "/api/admin/prompts")
      .then(function (prompts) {
        $("system-prompt").value = prompts.systemPrompt || "";
        $("user-prompt").value = prompts.userPrompt || "";
        $("user-source").textContent = prompts.userPromptIsDefault
          ? "Using the shared default template."
          : "Using this tenant's own template.";
        updateCounters();
      })
      .catch(function (error) { show(error.message, true); });
  }

  $("system-prompt").addEventListener("input", updateCounters);
  $("user-prompt").addEventListener("input", updateCounters);

  $("save-prompts").addEventListener("click", function () {
    var user = $("user-prompt").value;
    call("PUT", "/api/admin/prompts", {
      systemPrompt: $("system-prompt").value,
      userPrompt: user.trim() === "" ? null : user,
    })
      .then(function () {
        show("Prompts saved. The next answer uses them.");
        loadPrompts();
      })
      .catch(function (error) { show(error.message, true); });
  });

  $("reset-user-prompt").addEventListener("click", function () {
    if (!window.confirm("Replace the user prompt with the shared default?")) { return; }
    call("POST", "/api/admin/prompts/reset-user")
      .then(function () {
        show("The shared default user prompt is in use.");
        loadPrompts();
      })
      .catch(function (error) { show(error.message, true); });
  });

  $("try-button").addEventListener("click", function () {
    var question = $("try-question").value.trim();
    if (!question) { show("Enter a question to try.", true); return; }
    var answer = $("try-answer");
    answer.hidden = false;
    answer.textContent = "Thinking…";
    call("POST", "/api/admin/prompts/try", {
      question: question,
      systemPrompt: $("system-prompt").value,
      userPrompt: $("user-prompt").value,
    })
      .then(function (result) { answer.textContent = result.answer; })
      .catch(function (error) { answer.textContent = error.message; });
  });

  document.querySelectorAll("[data-history]").forEach(function (b) {
    b.addEventListener("click", function () { loadHistory(b.getAttribute("data-history")); });
  });

  function loadHistory(kind) {
    call("GET", "/api/admin/prompts/history?kind=" + encodeURIComponent(kind))
      .then(function (versions) {
        var body = $("history-body");
        body.textContent = "";
        if (versions.length === 0) {
          messageRow(body, 5, "No earlier versions yet.");
          return;
        }
        versions.forEach(function (version) {
          var tr = document.createElement("tr");
          tr.appendChild(cell(formatDate(version.changedAt)));
          tr.appendChild(cell(version.changedBy));
          tr.appendChild(cell(version.kind));
          var preview = version.content.length > 160 ? version.content.slice(0, 160) + "…" : version.content;
          tr.appendChild(cell(preview || "(shared default)"));
          var actions = document.createElement("td");
          actions.appendChild(button("Restore", function () {
            if (!window.confirm("Restore this earlier " + version.kind.toLowerCase() + " prompt?")) { return; }
            call("POST", "/api/admin/prompts/versions/" + version.id + "/rollback")
              .then(function () {
                show("Restored. The previous value is kept in history.");
                loadPrompts();
                loadHistory(kind);
              })
              .catch(function (error) { show(error.message, true); });
          }));
          tr.appendChild(actions);
          body.appendChild(tr);
        });
      })
      .catch(function (error) { show(error.message, true); });
  }

  // ------------------------------------------------------------ audit

  function loadAudit() {
    call("GET", "/api/admin/audit")
      .then(function (entries) {
        var body = $("audit-body");
        body.textContent = "";
        if (entries.length === 0) {
          messageRow(body, 4, "No changes recorded yet.");
          return;
        }
        entries.forEach(function (entry) {
          var tr = document.createElement("tr");
          tr.appendChild(cell(formatDate(entry.occurredAt)));
          tr.appendChild(cell(entry.actor));
          tr.appendChild(cell(entry.action));
          tr.appendChild(cell(entry.detail || ""));
          body.appendChild(tr);
        });
      })
      .catch(function (error) { show(error.message, true); });
  }

  // Start on the documents tab.
  loadDocuments();
})();
