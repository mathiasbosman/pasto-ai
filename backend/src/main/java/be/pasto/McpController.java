package be.pasto;

import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class McpController {
    private final McpService integrations;
    private final VoiceSessions sessions;

    McpController(McpService integrations, VoiceSessions sessions) {
        this.integrations = integrations;
        this.sessions = sessions;
    }

    @GetMapping("/integrations")
    List<McpService.Integration> integrations() {
        return integrations.integrations();
    }

    @PostMapping("/integrations/{id}/test")
    List<McpService.DiscoveredTool> test(@PathVariable String id) {
        return integrations.test(id);
    }

    @PostMapping("/sessions/{id}/tools/{alias}")
    McpService.ToolResult call(@PathVariable UUID id, @PathVariable String alias, HttpServletRequest request) {
        String owner = request.getSession(false).getId();
        sessions.beginToolRun(id, owner);
        try {
            var result = integrations.call(alias);
            sessions.requireActive(id, owner);
            return result;
        } finally {
            sessions.finishToolRun(id, owner);
        }
    }
}
