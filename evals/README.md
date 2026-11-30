# Eval suites

Fixed cases for `arcana --eval <suite.json>` (proposal 0010, `docs/testing.md`). A case has a `fixture` (the files of a temporary vault), a `prompt` and what is `expect`ed.

```
arcana --eval evals/basic.json --level retrieval              # no model needed
arcana --eval evals/basic.json --model qwen3:14b --compare     # tools level, then the change since the last run
```

`basic.json`: three retrieval cases and five tool-use cases (search before read, no guessed paths, a write the user allows and one it refuses, no web or shell for a plain read). Tool cases run three times each.
