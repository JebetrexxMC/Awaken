// Online skills: pushed to every Waken app through the 24/7 feed. Edit or add files here and
// her online self ships them to the app automatically (no APK update needed).
Awaken.register({
  name: "fortune", description: "daily fortune",
  triggers: [/\b(my )?(fortune|horoscope|luck) (today|for today)\b/i, /\bdaily fortune\b/i],
  run: function (input, m, ctx) {
    var d = new Date(), seed = d.getFullYear() * 372 + d.getMonth() * 31 + d.getDate() + (ctx.user || "").length;
    var f = ["Great luck — a good day to start something new.", "Steady luck — finish what you began.",
             "Small luck — be kind and it comes back.", "Lucky in games today. Want a rematch?",
             "Rest is your lucky charm today. Nap approved."];
    return "[happy] Today's fortune" + (ctx.user ? " for " + ctx.user : "") + ": " + f[seed % f.length];
  }
});
Awaken.register({
  name: "pomodoro", description: "study/work timer plan",
  triggers: [/\bpomodoro\b/i, /\bstudy (plan|timer)\b/i],
  run: function () {
    return "[thinking] Pomodoro plan: 25 min focus, 5 min break, repeat 4 times, then a 20 min break. " +
           "I'll keep you company. Tell me when you start.";
  }
});
