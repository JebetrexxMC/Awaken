// Personality skills: jokes, comfort, motivation.
Awaken.register({
  name: "joke", description: "tell a joke",
  triggers: [/\b(tell me a |a )?joke\b/i, /\bmake me laugh\b/i],
  run: function () {
    return "[happy] " + Awaken.pick([
      "Why do programmers prefer dark mode? Because light attracts bugs.",
      "I told my computer I needed a break... it said 'No problem, I'll go to sleep.' Same, honestly.",
      "Why was the math book sad? It had too many problems. I could solve them though.",
      "Why did the history teacher love dates? Because they were always in the past tense... wait, that's grammar. Oops.",
      "I'm reading a book about anti-gravity. It's impossible to put down.",
      "Why don't skeletons fight each other? They don't have the guts.",
      "What's an AI's favorite snack? Micro-chips. ...I'm hungry now."
    ]);
  }
});
Awaken.register({
  name: "motivate", description: "motivation",
  triggers: [/\b(motivate me|i need motivation|encourage me|inspire me)\b/i],
  run: function (input, m, ctx) {
    var n = ctx.user ? ", " + ctx.user : "";
    return "[happy] " + Awaken.pick([
      "Hey" + n + ", small steps still count. Do one tiny thing right now and I'll cheer for you.",
      "You've survived every hard day so far" + n + ". That's a 100% success rate. I believe in you.",
      "Progress, not perfection" + n + ". I'm right here with you."
    ]);
  }
});
Awaken.register({
  name: "hug", description: "virtual hug / headpat",
  triggers: [/\b(hug me|\*hugs?\*|headpat|pat pat|give me a hug)\b/i],
  run: function () { return "[happy] *hugs you tight* There. Recharged. You can do anything now."; }
});
