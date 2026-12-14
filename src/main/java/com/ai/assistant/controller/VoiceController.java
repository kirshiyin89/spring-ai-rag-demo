package com.ai.assistant.controller;

import com.ai.assistant.service.media.SpeechToTextService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Turns a recorded voice question into text. The chat widget puts the text into the input box so
 * the employee can check it before sending it as a normal question.
 */
@RestController
@RequestMapping("/api/voice")
@RequiredArgsConstructor
public class VoiceController {

  private final SpeechToTextService speechToTextService;

  @PostMapping(value = "/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public String transcribe(@RequestPart("audio") MultipartFile audio) {
    return speechToTextService.transcribe(audio);
  }
}
