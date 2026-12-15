package com.ai.assistant.service.chat;

/**
 * Which kind of help the employee asked for. The widget sends it with every question.
 *
 * <ul>
 *   <li>{@link #DOCS}: a knowledge question, answered from the internal documents. A ticket is
 *       only prepared when the employee explicitly asks for one.</li>
 *   <li>{@link #SUPPORT}: a support request. Every new question starts the IT intake, which
 *       collects the details an IT engineer needs before a ticket is drafted.</li>
 * </ul>
 *
 * <p>The mode only changes how a new question is routed. A draft that is already waiting for
 * approval is handled the same way in both modes.
 */
public enum ChatMode {
  DOCS,
  SUPPORT
}
