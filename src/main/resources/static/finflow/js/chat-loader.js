/*
 * FinFlow chat widget loader.
 *
 * Every employee page loads this script, so the assistant appears on all pages. The widget
 * modules live in js/finflow-chat/. The chat is same-origin and authenticated, so no API
 * address is configured here.
 */
(function () {
  "use strict";

  var script = document.currentScript;
  if (!script) {
    return;
  }

  var widgetUrl = new URL("finflow-chat/widget.js", script.src).href;

  import(widgetUrl)
    .then(function (widget) {
      widget.mountFinflowChat({ apiBase: "" });
    })
    .catch(function (error) {
      console.error("FinFlow chat widget could not be loaded.", error);
    });
})();
