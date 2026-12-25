# Built from the main folder, because it shares the prompts and the web page of agent-service.
FROM python:3.13-slim
WORKDIR /app
COPY langgraph-agent/requirements.txt .
RUN pip install --no-cache-dir --disable-pip-version-check -r requirements.txt
COPY agent-service/src/main/resources/prompts prompts
COPY agent-service/src/main/resources/static static
COPY langgraph-agent/agent agent
RUN useradd --system app
USER app
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PROMPTS_DIR=/app/prompts STATIC_DIR=/app/static
CMD ["python", "-m", "agent.service"]
