"use strict";

/* weatherapi.com client for the weather tile. The key and place come from scripts/local-config.js
 * (git-ignored), never from this file. Reads only: one forecast request per refresh. */

(function exposeWeather(global) {
  const ENDPOINT = "https://api.weatherapi.com/v1/forecast.json";

  function url(key, query) {
    return `${ENDPOINT}?key=${encodeURIComponent(key)}&q=${encodeURIComponent(query)}&days=3&aqi=no&alerts=no`;
  }

  /* weatherapi.com response -> the few fields the tile shows. Throws on an unexpected shape. */
  function parse(json) {
    const current = json && json.current;
    const days = json && json.forecast && json.forecast.forecastday;
    if (!current || !Array.isArray(days)) throw new Error("Unexpected weather response");
    return {
      updatedEpoch: current.last_updated_epoch,
      text: current.condition ? current.condition.text : null,
      tempC: current.temp_c,
      feelsC: current.feelslike_c,
      humidity: current.humidity,
      windKph: current.wind_kph,
      windDir: current.wind_dir,
      days: days.map((entry) => ({
        date: entry.date,
        minC: entry.day.mintemp_c,
        maxC: entry.day.maxtemp_c,
        rainChance: entry.day.daily_chance_of_rain,
        text: entry.day.condition ? entry.day.condition.text : null,
      })),
    };
  }

  async function load(key, query) {
    const response = await global.fetch(url(key, query), { cache: "no-store" });
    let payload = null;
    try { payload = await response.json(); } catch { /* not JSON */ }
    if (!response.ok) {
      const reason = payload && payload.error && payload.error.message;
      throw new Error(reason || `HTTP ${response.status}`);
    }
    return parse(payload);
  }

  global.Watch6RWeather = { url, parse, load };
})(globalThis);
