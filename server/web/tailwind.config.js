/** @type {import('tailwindcss').Config} */
export default {
  content: ["./index.html", "./src/**/*.{ts,tsx}"],
  theme: {
    // Colours resolve to the design tokens in tokens.css (single source of truth, light + dark).
    colors: {
      transparent: "transparent", current: "currentColor", white: "#fff", black: "#000",
      bg: "var(--bg)", panel: "var(--panel)", s1: "var(--s1)", s2: "var(--s2)", line: "var(--line)",
      fg: "var(--tx)", muted: "var(--t2)", subtle: "var(--t3)", inv: "var(--inv)", "inv-fg": "var(--inv-tx)",
      plate: "var(--plate)", accent: "var(--acc)", success: "var(--success)", warning: "var(--warning)", error: "var(--error)",
    },
    extend: {
      fontFamily: { sans: ['"JTV Sans"', "system-ui", "sans-serif"] },
      borderRadius: { pic: "8px", row: "12px", panel: "20px" },
    },
  },
  plugins: [],
};
