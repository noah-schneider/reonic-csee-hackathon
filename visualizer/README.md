# Checklist visualizer

See [../AGENTS.md](../AGENTS.md#checklist-visualizer-visualizer) for usage, the filled checklist format and `progress.json`.

```sh
npm install && npm run dev
```

Open [the pilot](http://127.0.0.1:5173/#pilot) to inspect a visit and jump to a disputed field. To see the actual answer, load the corresponding local `.filled.json` file. Langfuse links require access to the project. The review counts are a snapshot. See the [refresh instructions](../backend/eval/reports/langfuse-evaluation.md#review-and-refresh).
