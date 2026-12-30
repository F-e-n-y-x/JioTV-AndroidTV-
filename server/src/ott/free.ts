/**
 * Videos Jio gives every JioTV account, whatever its plan. Keep the same as the app's FreeOtt.kt, which says why only
 * these are listed.
 */
export const FREE: { id: string; name: string; language: string }[] = [
  { id: "310016", name: "ABP News", language: "Hindi" },
  { id: "310060", name: "CNBC Awaaz", language: "Hindi" },
  { id: "310061", name: "News18 Rajasthan", language: "Hindi" },
  { id: "310015", name: "Brahma Kumaris", language: "Hindi" },
  { id: "310059", name: "News18 Bihar Jharkhand", language: "Hindi" },
  { id: "310018", name: "ABP Majha", language: "Marathi" },
  { id: "310062", name: "News18 Lokmat", language: "Marathi" },
  { id: "310020", name: "ABP Sanjha", language: "Punjabi" },
  { id: "310017", name: "ABP Ananda", language: "Bengali" },
  { id: "310058", name: "News18 Kerala", language: "Malayalam" },
  { id: "310057", name: "News18 Tamil Nadu", language: "Tamil" },
  { id: "310043", name: "World Chess Show", language: "English" },
];
export const languageOf = (id: string): string | null => FREE.find((f) => f.id === id)?.language ?? null;
export const isFree = (id: string): boolean => FREE.some((f) => f.id === id);
