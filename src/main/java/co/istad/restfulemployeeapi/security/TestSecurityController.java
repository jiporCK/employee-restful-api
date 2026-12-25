package co.istad.restfulemployeeapi.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/security")
@Slf4j
public class TestSecurityController {

    @GetMapping
    public void viewTokenValue(
            JwtAuthenticationToken token
    ) {

        log.info("Subject: {}", token.getName());
        log.info("Full Name: {}", token.getTokenAttributes().get("name"));

    }

}
