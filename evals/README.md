# Eval suites

Fixed cases for `arcana --eval <suite.json>` (proposal 0010, `docs/testing.md`). A case has a `fixture` (the files of a temporary vault), a `prompt` and what is `expect`ed.

```
arcana --eval evals/basic.json --level retrieval                  # no model needed
arcana --eval evals/tools-core.json --model qwen3:14b --compare    # tool use, then the change since the last run
arcana --eval evals/answers.json --model qwen3:14b --judge qwen3:30b   # a judge scores the answers against a rubric
```

| Suite | Level | Cases |
|---|---|---|
| `basic.json` | retrieval and tools | 3 retrieval cases and 5 tool cases (the first small baseline) |
| `tools-core.json` | tools | 16 cases, each run 3 times: search before read, read by name, no web or shell for plain reading, a write the user allows and one it refuses, delete asks, asking when information is missing, a tag change |
| `answers.json` | answer | 2 cases: a judge model checks the answer against a rubric and must quote the sentence for every item it accepts (Arcana checks the quote is really there) |

Use a different `--judge` than `--model` when you can: a model grading its own answer is marked as such in the result.
