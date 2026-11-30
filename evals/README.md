# Eval suites

The suites that ship with Arcana live in `core/src/main/resources/evals/` and run **by name**; your own go in `<vault>/.arcana/evals/<name>.json` (or give any `.json` file). A case has a `fixture` (the files of a temporary vault), a `prompt` and what is `expect`ed. Format and levels: `docs/testing.md`, plan: `proposals/0010-evals.md`.

```
arcana --eval retrieval --embed nomic-embed-text                   # words, meaning and both; needs an embedding model for the last two
arcana --eval tools-core --model qwen3:14b --compare                # tool use, then the change since the last run
arcana --eval answers --model qwen3:14b --judge qwen3:30b          # a judge scores the answers against a rubric
arcana --eval-generate mine --limit 100 --mode both                # questions made from YOUR notes, then:  arcana --eval mine --embed nomic-embed-text
```

In Chat: `/eval` lists the suites, `/eval tools-core` runs one on the current model (`/eval answers answer` one level only).

| Suite | Level | Cases |
|---|---|---|
| `basic` | retrieval and tools | 3 retrieval cases and 5 tool cases (a small first baseline) |
| `retrieval` | retrieval | 8 cases over six notes: exact words, paraphrases (meaning) and both |
| `tools-core` | tools | 16 cases, each run 3 times: search before read, read by name, no web or shell for plain reading, a write the user allows and one that is refused and leaves nothing, delete asks, asking when information is missing (in words or with ask_user), a tag change |
| `mcp-open` | tools | 4 cases that use two open MCP servers on the internet (DeepWiki, Microsoft Learn), read-only, 2 runs each: the right tool is called, a call the case does not approve is refused and reported, the right server of two is picked. **Needs internet**; a case brings its servers with the `mcp` field |
| `answers` | answer | 2 cases: a judge model checks the answer against a rubric and must quote the sentence for every item it accepts (Arcana checks the quote is really there) |

Use a different `--judge` than `--model` when you can: a model grading its own answer is marked as such in the result.
