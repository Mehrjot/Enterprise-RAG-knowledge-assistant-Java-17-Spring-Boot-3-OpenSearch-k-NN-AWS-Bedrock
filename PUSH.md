# Pushing to GitHub

The repo is already initialised and committed on branch `main`. You only need to
create the remote and push.

---

## 1. Create the empty repo on GitHub

Go to https://github.com/new

- **Name:** `enginedoc`
- **Description:** `Enterprise RAG knowledge assistant — Java 17, Spring Boot 3, OpenSearch k-NN, AWS Bedrock`
- **Public** (a private repo is invisible to recruiters, which defeats the purpose)
- **Do NOT** tick "Add a README", "Add .gitignore", or "Choose a license"

That last point matters. Initialising the remote with files creates a divergent
history and your first push gets rejected — the single most common way this step
goes wrong.

---

## 2. Push

From inside the `enginedoc` folder:

```bash
git remote add origin https://github.com/<your-username>/enginedoc.git
git push -u origin main
```

If it asks for a password, GitHub no longer accepts account passwords over HTTPS.
Create a personal access token at
**Settings → Developer settings → Personal access tokens → Tokens (classic)**,
scope `repo`, and paste the token as the password.

### If the folder lost its `.git` directory during download

Some download paths strip dotfolders. Check with `git log`. If it errors:

```bash
git init
git add -A
git commit -m "EngineDoc: enterprise RAG knowledge assistant in Java/Spring Boot"
git branch -M main
git remote add origin https://github.com/<your-username>/enginedoc.git
git push -u origin main
```

---

## 3. Immediately after pushing

**Check the Actions tab.** The CI workflow runs `mvn test` and a Docker build on
every push. If it's red, fix it before showing anyone the link — a repo with a
failing badge reads worse than a repo with no CI at all.

The most likely first failure is a compile error in a file I couldn't compile
here (no Maven in this environment — only the chunker and parser were verified by
execution). If CI fails, read the error, fix, and push again. That is normal.

**Set the repo's About section** (gear icon, top right of the repo page):
- Description: as above
- Topics: `java` `spring-boot` `rag` `opensearch` `aws-bedrock` `llm` `vector-search`

Topics matter more than people expect — they're how GitHub search surfaces you.

---

## 4. Then generate the real numbers

Pushing the code is not the finish line. The reason this project exists is to
replace the bracketed placeholders in your STAR stories with measurements.

Follow **step 6 in `SETUP.md`**: run the evaluation harness with
`EMBEDDING_MODE=bedrock`, save the JSON output, and tune `min-top-score`.

Until you do that, the project is real but the numbers are not — and the numbers
are what a Dive Deep round is going to ask for.

---

## 5. Link it on your resume

Point the link at the repository, not your profile root:

```
github.com/<your-username>/enginedoc
```

A recruiter who lands on your profile and has to hunt for the project you just
claimed reads that as carelessness. It's a free point; take it.
