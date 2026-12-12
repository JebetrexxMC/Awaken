# Awaken skills (extensions)

Drop a `.js` file here (bundled) or add one from **Settings → Add skill** (stored on device).

```js
Awaken.register({
  name: "greet",
  description: "say hi in Japanese",
  triggers: [/\bkonnichiwa\b/i],
  run: function (input, match, ctx) {
    return "[happy] Konnichiwa, " + (ctx.user || "friend") + "!";
  }
});
```

Start a reply with an emotion tag (`[happy]`, `[sad]`, `[thinking]`, `[gaming]`, …) to change Awaken's expression.
Skills run in a sandboxed JavaScript engine with no network or file access.
