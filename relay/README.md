# TAG ZONE relay (online mode)

Phones normally need one shared hotspot. With this tiny server **friends and enemies can join from anywhere
with mobile data** using the same 4-digit room code. The game rules still run on the host phone; the relay
only forwards messages (no accounts, no data stored).

## 1. Deploy (free, ~5 minutes) - pick one

**Render.com** (easiest): push this project to GitHub -> Render -> New -> *Blueprint* -> select the repo
(`render.yaml` is in the root). When it is live you get `https://tagzone-relay-xxxx.onrender.com`.
The free plan sleeps after ~15 min idle (first connect can take ~30 s) - open `<url>/health` once before playing.

**Docker anywhere** (Fly.io, Railway, VPS):
```
cd relay
docker build -t tagzone-relay .
docker run -p 8080:8080 tagzone-relay
```
Put it behind HTTPS (Render / Fly / Railway do this for you). Android needs `wss://` for public servers.

**Local test**: `cd relay && npm install && npm test` then `npm start`.

## 2. Use it in the app
Settings -> *Online server URL* -> `wss://tagzone-relay-xxxx.onrender.com` (use `wss://`, not https). Home -> **ONLINE**.
Host: 1 vs 1 / 2 vs 2 / CUSTOM ROOM -> share the 4-digit code. Others: ONLINE -> JOIN WITH CODE.
To bake the URL into the app for friends, set `DEFAULT_RELAY` in `data/Prefs.kt`.

## Protocol (for reference)
`/host?code=1234` (phone running the game) and `/join?code=1234` (players). Host receives
`{"from":"c1","d":"<payload>"}` / `{"from":"c1","ev":"open|close"}` and sends `{"to":"c1"|"*","d":"<payload>"}`.
Close codes: 4004 no such room, 4009 code in use, 4001 host left, 4013 full.
