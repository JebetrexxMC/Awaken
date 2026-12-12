// Awaken skill runtime core. Every skill calls Awaken.register({...}).
// A skill: { name, description, triggers: [RegExp], run(input, match, ctx) -> string|null }
var Awaken = (function () {
  var skills = [];
  var state = {};
  return {
    state: state,
    register: function (s) { skills.push(s); },
    list: function () { return skills.map(function (s) { return s.name + (s.description ? " — " + s.description : ""); }); },
    dispatch: function (input, userName) {
      var ctx = { user: userName, state: state };
      // active conversational games get first chance
      if (state.active) {
        var act = skills.filter(function (s) { return s.name === state.active; })[0];
        if (act && act.continue) { var r0 = act.continue(input, ctx); if (r0 != null) return r0; }
      }
      for (var i = 0; i < skills.length; i++) {
        var s = skills[i];
        for (var j = 0; j < (s.triggers || []).length; j++) {
          var m = input.match(s.triggers[j]);
          if (m) { var r = s.run(input, m, ctx); if (r != null) return r; }
        }
      }
      return null;
    },
    pick: function (arr) { return arr[Math.floor(Math.random() * arr.length)]; },
    rand: function (a, b) { return a + Math.floor(Math.random() * (b - a + 1)); }
  };
})();
