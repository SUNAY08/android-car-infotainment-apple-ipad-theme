# Privacy: iPad Theme by Gearware Auto

Short version: the app has no account, no ads and no tracking. It counts how many units use it, without knowing which ones, and you can switch that off.

## Counting without an ID

The shared version counts how many units use the theme. This is **on from the start** and can be switched off under **Appearance → Updates → Count this unit**.

Once a day, while the theme is open and online, the unit sends:

- app version, Android level, unit model, screen size and RAM in whole GB
- whether iPad Theme is the Home app, and how many times it was opened since the last count
- whether this is its first count ever, this week or this month (the unit works this out itself)
- once after an update: the version it had before
- the car brand picked in the app (and for Honda the model), or that none was picked

While the unit is on and online, it also says so every five minutes, so that the number of units that are on right now can be counted. This message holds one yes or no: whether the theme is in front, or another app such as Maps. The server only adds one to a total for that minute, and deletes these totals after two days.

**There is no ID, name, account, location or anything about what you do.** The server adds each daily value to a separate total, together with the country, then discards the request. It does not store the IP address, which Cloudflare, who runs the server, needs to deliver any request. Totals cannot be traced back to a unit, so there is nothing to look up or delete. They help decide which units and Android versions to support.

## Other connections

These belong to the features you use, and go straight from the unit to the service:

- **Updates:** GitHub, once a day. Switch it off under Appearance → Updates → Automatic checks.
- **Weather:** Open-Meteo gets the position of the car, rounded to about 100 m.
- **Maps, search and routes:** OpenStreetMap, OSRM, Photon, Nominatim and Overpass get the map area, search text or route.
- **Album art and lyrics:** iTunes, Deezer, LRCLIB and other lyrics services get the song title and artist.

Each of them sees the unit's internet address, as any website does. Gearware Auto receives none of this.

Contacts, calls, pictures and videos stay on the unit.

## Questions

Open an issue on [GitHub](https://github.com/SUNAY08/android-car-infotainment-apple-ipad-theme/issues) (public, so please leave out personal details). If this page changes, the date of the change is in the repository's history.
