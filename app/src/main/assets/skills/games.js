// Mini-games Awaken can play with you (she loves games).
Awaken.register({
  name: "dice", description: "roll dice like 'roll 2d6'",
  triggers: [/\broll\s+(\d*)d(\d+)\b/i, /\broll (?:a )?dice\b/i],
  run: function (input, m) {
    var n = m[2] ? (parseInt(m[1] || "1", 10)) : 1, sides = m[2] ? parseInt(m[2], 10) : 6;
    n = Math.min(n, 50);
    var rolls = []; for (var i = 0; i < n; i++) rolls.push(Awaken.rand(1, sides));
    var sum = rolls.reduce(function (a, b) { return a + b; }, 0);
    return "[gaming] *rolls* " + rolls.join(", ") + (n > 1 ? " — total " + sum : "") + "!";
  }
});
Awaken.register({
  name: "coin", description: "flip a coin",
  triggers: [/\b(flip|toss) (a )?coin\b/i],
  run: function () { return "[happy] *flips* It's " + Awaken.pick(["heads", "tails"]) + "!"; }
});
Awaken.register({
  name: "rps", description: "rock paper scissors",
  triggers: [/^(rock|paper|scissors)[.!]*$/i, /\brock paper scissors\b/i],
  run: function (input, m) {
    var moves = ["rock", "paper", "scissors"];
    var you = (m[1] || "").toLowerCase();
    if (!you) return "[gaming] Okay! Say rock, paper, or scissors. I won't peek... probably.";
    var me = Awaken.pick(moves);
    if (me === you) return "[surprised] I picked " + me + " too! Tie. Again?";
    var win = (you === "rock" && me === "scissors") || (you === "paper" && me === "rock") || (you === "scissors" && me === "paper");
    return win ? "[sad] I picked " + me + "... you win this time. Rematch!" : "[happy] I picked " + me + "! I win, hehe.";
  }
});
Awaken.register({
  name: "guess", description: "number guessing game",
  triggers: [/\b(guess(ing)? (the )?number|number game)\b/i],
  run: function (input, m, ctx) {
    ctx.state.active = "guess"; ctx.state.secret = Awaken.rand(1, 100); ctx.state.tries = 0;
    return "[gaming] I'm thinking of a number from 1 to 100. Guess it!";
  },
  continue: function (input, ctx) {
    var g = parseInt(input.replace(/[^0-9]/g, ""), 10);
    if (/\b(stop|quit|give up)\b/i.test(input)) { ctx.state.active = null; return "[happy] It was " + ctx.state.secret + "! Good game."; }
    if (isNaN(g)) return null;
    ctx.state.tries++;
    if (g === ctx.state.secret) { ctx.state.active = null; return "[happy] Yes! " + g + " in " + ctx.state.tries + " tries. You're good at this."; }
    return "[gaming] " + (g < ctx.state.secret ? "Higher" : "Lower") + "!";
  }
});
Awaken.register({
  name: "trivia", description: "history & science trivia quiz",
  triggers: [/\b(trivia|quiz me|quiz)\b/i],
  qs: [
    ["In what year did the Philippines declare independence from Spain?", "1898"],
    ["Which empire built Machu Picchu?", "inca"],
    ["What is the chemical symbol for gold?", "au"],
    ["Who was the first emperor of Rome?", "augustus"],
    ["What planet has the most moons as of 2024?", "saturn"],
    ["In what year did World War II end?", "1945"],
    ["What is the largest ocean on Earth?", "pacific"],
    ["Who wrote 'Noli Me Tangere'?", "rizal"],
    ["What is the derivative of x^2?", "2x"],
    ["Which dynasty built most of the Great Wall we see today?", "ming"]
  ],
  run: function (input, m, ctx) {
    var q = Awaken.pick(this.qs); ctx.state.active = "trivia"; ctx.state.q = q;
    return "[gaming] Trivia time! " + q[0];
  },
  continue: function (input, ctx) {
    var q = ctx.state.q; ctx.state.active = null;
    if (input.toLowerCase().indexOf(q[1]) >= 0) return "[happy] Correct! The answer is " + q[1] + ". Want another? Say 'quiz'.";
    return "[thinking] Close, but the answer is " + q[1] + ". Say 'quiz' for another one!";
  }
});
