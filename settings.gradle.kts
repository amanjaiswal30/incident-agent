rootProject.name = "incident-agent"

include(
    "demo-system:order-api",
    "demo-system:order-worker",
    "mcp-support",
    "tools-server",
    "agent-service",
    "gateway",
)
