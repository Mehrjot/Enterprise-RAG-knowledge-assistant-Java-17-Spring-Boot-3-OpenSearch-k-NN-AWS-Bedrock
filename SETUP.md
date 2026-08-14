# Setup: run it, push it, deploy it

## 1. Prerequisites

- Docker Desktop (running)
- JDK 17+
- Git

## 2. Get the Maven wrapper

The wrapper `.properties` is committed; generate the scripts once:

```bash
cd enginedoc
mvn -N wrapper:wrapper -Dmaven=3.9.6
```

No Maven installed? Download it, or just use Docker — `./scripts.sh up` builds
inside the container and needs no local Maven at all.

## 3. Run it locally

```bash
./scripts.sh up        # OpenSearch + app, waits for health
./scripts.sh ingest    # indexes sample-docs/
./scripts.sh ask "What is the maximum retry count for the ingestion pipeline?"
./scripts.sh ask "Who won the 2019 Cricket World Cup?"   # should REFUSE
./scripts.sh eval      # golden set metrics
```

The second question refusing is the guardrail working. That refusal is a
feature, and it is the thing worth demonstrating in an interview.

Swagger UI: http://localhost:8080/swagger-ui.html

## 4. Run the tests

```bash
./mvnw test
```

## 5. Push to GitHub

```bash
git init
git add .
git commit -m "EngineDoc: enterprise RAG service in Java/Spring Boot"
git branch -M main
git remote add origin https://github.com/<your-username>/enginedoc.git
git push -u origin main
```

**Before you push, check:**
- No AWS keys anywhere. `git grep -i "AKIA"` should return nothing.
- `.env` is gitignored.
- The README renders correctly on GitHub.

## 6. Generate your real numbers

**This is the step that matters for your resume.**

The offline mode uses deterministic stub embeddings — the pipeline runs, but
similarity is meaningless. Numbers from local mode are noise and must never be
quoted.

For real numbers you need Bedrock access:

```bash
aws configure                       # or set env credentials
export EMBEDDING_MODE=bedrock
export LLM_MODE=bedrock
export BEDROCK_ENDPOINT=https://bedrock-runtime.ap-south-1.amazonaws.com
export AWS_REGION=ap-south-1

docker compose up -d --build
./scripts.sh ingest
./scripts.sh eval 8
```

Save that JSON output. Those figures — `recallAtK`, `faithfulness`,
`falseRefusalRate`, `p99LatencyMs`, and the cache hit rate from the ingest
report — are what replace the bracketed placeholders in your STAR stories.

**Then tune the gate.** The `min-top-score` default is a guess. Sweep it:

```bash
for t in 0.005 0.01 0.015 0.02 0.03 0.05; do
  echo "threshold=$t"
  docker compose exec -e ENGINEDOC_GUARDRAIL_MIN_TOP_SCORE=$t app true 2>/dev/null
  # simpler: edit application.yml, rebuild, re-run eval
done
```

Pick the operating point from the trade-off between `falseRefusalRate` and
`adversarialRefusalRate`. **Write down which value you chose and why** — that
is exactly the follow-up question you will be asked.

## 7. Deploy (optional)

Cheapest credible option is a single EC2 t3.small running Docker Compose.
ECS Fargate is the resume-friendlier answer but costs more.

```bash
# On the instance
sudo yum install -y docker git
sudo systemctl start docker
git clone https://github.com/<you>/enginedoc.git
cd enginedoc && sudo docker compose up -d
```

Open port 8080 in the security group, or put an ALB in front.

**Cost warning:** OpenSearch wants ~1GB RAM. A t3.micro will OOM. Use t3.small
minimum, and shut it down when you're not demoing — this is not free tier.

## 8. What to do next

In rough priority order:

1. **Run the eval with real embeddings and record the numbers.** Nothing else
   on this list matters as much.
2. **Tune `min-top-score` and document the choice.**
3. Swap the lexical reranker for Bedrock Rerank or a cross-encoder.
4. Wire the DynamoDB persistence for `ConversationMemory`.
5. Add a GitHub Actions workflow running `mvn test` on push.

Read `docs/INTERVIEW-NOTES.md` before any interview where this project appears.
