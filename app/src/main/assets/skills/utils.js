// Utility skills: conversions, encoders, generators.
Awaken.register({
  name: "units", description: "convert units, e.g. '5 km to miles'",
  triggers: [/(-?\d+(?:\.\d+)?)\s*([a-z°]+)\s+(?:to|in)\s+([a-z°]+)/i],
  table: {
    km: ["m", 1000], m: ["m", 1], cm: ["m", 0.01], mm: ["m", 0.001], mi: ["m", 1609.344], mile: ["m", 1609.344], miles: ["m", 1609.344],
    ft: ["m", 0.3048], feet: ["m", 0.3048], foot: ["m", 0.3048], inch: ["m", 0.0254], inches: ["m", 0.0254], in: ["m", 0.0254], yd: ["m", 0.9144],
    kg: ["kg", 1], g: ["kg", 0.001], lb: ["kg", 0.45359237], lbs: ["kg", 0.45359237], pounds: ["kg", 0.45359237], oz: ["kg", 0.028349523],
    l: ["l", 1], liter: ["l", 1], liters: ["l", 1], ml: ["l", 0.001], gal: ["l", 3.785411784], gallon: ["l", 3.785411784], gallons: ["l", 3.785411784],
    s: ["s", 1], sec: ["s", 1], min: ["s", 60], minutes: ["s", 60], h: ["s", 3600], hr: ["s", 3600], hours: ["s", 3600], days: ["s", 86400], day: ["s", 86400],
    kmh: ["mps", 1 / 3.6], mph: ["mps", 0.44704], mps: ["mps", 1],
    gb: ["b", 1e9], mb: ["b", 1e6], kb: ["b", 1e3], tb: ["b", 1e12]
  },
  run: function (input, m) {
    var v = parseFloat(m[1]), a = m[2].toLowerCase(), b = m[3].toLowerCase();
    var temps = { c: 1, celsius: 1, "°c": 1, f: 1, fahrenheit: 1, "°f": 1, k: 1, kelvin: 1 };
    if (temps[a] && temps[b]) {
      var c = /^(c|celsius|°c)$/.test(a) ? v : /^(f|fahrenheit|°f)$/.test(a) ? (v - 32) * 5 / 9 : v - 273.15;
      var out = /^(c|celsius|°c)$/.test(b) ? c : /^(f|fahrenheit|°f)$/.test(b) ? c * 9 / 5 + 32 : c + 273.15;
      return "[thinking] " + v + " " + a + " = " + (Math.round(out * 100) / 100) + " " + b;
    }
    var A = this.table[a], B = this.table[b];
    if (!A || !B || A[0] !== B[0]) return null;
    var r = v * A[1] / B[1];
    return "[thinking] " + v + " " + a + " = " + (Math.round(r * 10000) / 10000) + " " + b;
  }
});
Awaken.register({
  name: "password", description: "generate a strong password",
  triggers: [/\b(generate|make|create) (a )?(strong )?password\b/i],
  run: function () {
    var cs = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%^&*-_";
    var arr = new Uint32Array(20); crypto.getRandomValues(arr);
    var p = ""; for (var i = 0; i < 20; i++) p += cs[arr[i] % cs.length];
    return "[neutral] Here's a strong 20-character password: " + p + "\nKeep it somewhere safe, okay?";
  }
});
Awaken.register({
  name: "base64", description: "base64 encode/decode",
  triggers: [/\bbase64 (encode|decode)\s+(.+)$/i],
  run: function (input, m) {
    try {
      if (m[1].toLowerCase() === "encode") return "[neutral] " + btoa(unescape(encodeURIComponent(m[2])));
      return "[neutral] " + decodeURIComponent(escape(atob(m[2].trim())));
    } catch (e) { return "[sad] That doesn't look like valid base64."; }
  }
});
Awaken.register({
  name: "morse", description: "text to Morse code",
  triggers: [/\b(?:to )?morse(?: code)?\s*[:\-]?\s+(.+)$/i],
  map: { a: ".-", b: "-...", c: "-.-.", d: "-..", e: ".", f: "..-.", g: "--.", h: "....", i: "..", j: ".---", k: "-.-", l: ".-..", m: "--", n: "-.", o: "---", p: ".--.", q: "--.-", r: ".-.", s: "...", t: "-", u: "..-", v: "...-", w: ".--", x: "-..-", y: "-.--", z: "--..", "0": "-----", "1": ".----", "2": "..---", "3": "...--", "4": "....-", "5": ".....", "6": "-....", "7": "--...", "8": "---..", "9": "----.", " ": "/" },
  run: function (input, m) {
    var self = this;
    return "[happy] " + m[1].toLowerCase().split("").map(function (c) { return self.map[c] || ""; }).join(" ");
  }
});
Awaken.register({
  name: "count", description: "count words/characters: 'count words <text>'",
  triggers: [/^count (words|characters|chars) (?:in )?(.+)$/i],
  run: function (input, m) {
    var t = m[2];
    return /word/i.test(m[1]) ? "[neutral] That has " + t.trim().split(/\s+/).length + " words." : "[neutral] That has " + t.length + " characters.";
  }
});
