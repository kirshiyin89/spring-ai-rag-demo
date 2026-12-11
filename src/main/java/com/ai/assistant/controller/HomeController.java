package com.ai.assistant.controller;

import com.ai.assistant.config.SecurityConfig;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Sends a visitor of the bare address to the FinFlow site. */
@Controller
public class HomeController {

  @GetMapping("/")
  public String home() {
    return "redirect:" + SecurityConfig.LANDING_PATH;
  }
}
