/*
 * Shared behaviour for every FinFlow page: shows who is signed in, offers the admin link to
 * admins, and wires the sign-out form. The server enforces access; this only changes what the
 * page shows.
 */
(function () {
  "use strict";

  function setText(id, value) {
    var element = document.getElementById(id);
    if (element) {
      element.textContent = value;
    }
  }

  // "kristina.nikolova" -> "KN". Only used for the avatar; the full name stays in the header.
  function initialsFor(username) {
    var parts = username.split(/[^A-Za-z0-9]+/).filter(Boolean);
    var letters = parts.slice(0, 2).map(function (part) { return part.charAt(0); }).join("");
    return (letters || username.charAt(0) || "?").toUpperCase();
  }

  // The username is shown as the display name, with the first part capitalised.
  function displayNameFor(username) {
    var first = username.split(/[^A-Za-z0-9]+/).filter(Boolean)[0] || username;
    return first.charAt(0).toUpperCase() + first.slice(1);
  }

  fetch("/api/me", { credentials: "same-origin", headers: { Accept: "application/json" } })
    .then(function (response) {
      if (response.status === 401) {
        window.location.assign("/login");
        return null;
      }
      return response.ok ? response.json() : null;
    })
    .then(function (me) {
      if (!me) {
        return;
      }
      setText("account-name", me.username);
      setText("account-initials", initialsFor(me.username));
      setText("greeting-name", displayNameFor(me.username));
      var isAdmin = me.roles.indexOf("ADMIN") !== -1 || me.roles.indexOf("IT_ADMIN") !== -1;
      var adminLink = document.getElementById("admin-link");
      if (adminLink && isAdmin) {
        adminLink.hidden = false;
      }
    })
    .catch(function () {
      // The page still works without the name in the header.
    });

  var logout = document.getElementById("logout-form");
  if (logout) {
    logout.addEventListener("submit", function (event) {
      event.preventDefault();
      fetch("/api/chat/csrf", { credentials: "same-origin", headers: { Accept: "application/json" } })
        .then(function (response) { return response.json(); })
        .then(function (csrf) {
          var input = logout.querySelector("input[name='_csrf']");
          if (input) {
            input.value = csrf.token;
          }
          logout.submit();
        })
        .catch(function () {
          logout.submit();
        });
    });
  }
})();
