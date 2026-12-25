# Built from the main folder, because it shares the prompts of agent-service.
FROM python:3.13-slim
WORKDIR /app
COPY langgraph-agent/requirements.txt .
RUN pip install --no-cache-dir --disable-pip-version-check -r requirements.txt
COPY agent-service/src/main/resources/prompts prompts
COPY langgraph-agent/agent agent
RUN useradd --system app && mkdir /data && chown app /data
USER app
ENV PYTHONUNBUFFERED=1 PROMPTS_DIR=/app/prompts DATA_DIR=/data
CMD ["python", "-m", "agent.service"]
