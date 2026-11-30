#!/bin/bash
# Starts the server jar on :8093 against the local munim_e2e database (never Supabase).
# Build the jar first: cd server && ./mvnw -q package -DskipTests
# Another port, next to a copy already on 8093/5193: E2E_API_PORT=8094 E2E_WEB_PORT=5194 (and E2E_DB_URL).
# Several at once: also E2E_RUN_TAG=-b (own server-b.log/.pid, vite-b.log/.pid and Vite cache; stop.sh with the same tag).
DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$DIR/../../.." && pwd)"
JAR="${SERVER_JAR:-$ROOT/server/target/server-0.0.1-SNAPSHOT.jar}"
JAVA="${JAVA_BIN:-java}"
SECRETS="$DIR/secrets.json"
if [ ! -f "$JAR" ]; then
  echo "No server jar at $JAR. Build it: cd server && ./mvnw -q package -DskipTests" >&2
  exit 1
fi
# A random JWT secret and super-admin password for this machine only (git-ignored).
if [ ! -f "$SECRETS" ]; then
  node -e 'const c=require("crypto");require("fs").writeFileSync(process.argv[1],JSON.stringify({jwtSecret:c.randomBytes(48).toString("base64"),adminEmail:"admin@verify.test",adminPassword:"Adm-"+c.randomBytes(9).toString("base64url")},null,2))' "$SECRETS"
fi
API_PORT="${E2E_API_PORT:-8093}"
WEB_PORT="${E2E_WEB_PORT:-5193}"
export PORT="$API_PORT"
export SUPABASE_DB_URL="${E2E_DB_URL:-jdbc:postgresql://localhost:5432/munim_e2e}"
export SUPABASE_DB_USER="${E2E_DB_USER:-postgres}"
export SUPABASE_DB_PASSWORD="${E2E_DB_PASSWORD:-admin}"
export APP_JWT_SECRET="$(node -p "require('$SECRETS').jwtSecret")"
export SUPER_ADMIN_EMAIL="$(node -p "require('$SECRETS').adminEmail")"
export SUPER_ADMIN_PASSWORD="$(node -p "require('$SECRETS').adminPassword")"
# Firm addresses on *.localhost by default: each address signs in through the hand-over.
# E2E_BASE_DOMAIN=lvh.me E2E_COOKIE_DOMAIN=lvh.me shares one sign-in across them, as in production.
export APP_BASE_DOMAIN="${E2E_BASE_DOMAIN:-localhost}"
[ -n "$E2E_COOKIE_DOMAIN" ] && export APP_COOKIE_DOMAIN="$E2E_COOKIE_DOMAIN"
# Plain http here, so the session cookie can't be Secure (browsers would drop it on lvh.me).
export APP_COOKIE_SECURE=false
# Email is off here: the Contact us form's 6-digit code comes back in the reply (EmailChecks).
export EMAIL_CODES_IN_REPLY=true
# Every check signs up its own firm from this address: no sign-up limit here.
export APP_SIGNUP_PER_HOUR=100000
# WhatsApp from the firm's own number, for c22: E2E_WHATSAPP=1 ./run/start-server.sh. The server then talks to
# c22's local stand-in for Meta's Graph API (E2E_WHATSAPP_PORT, 8100 by default), never to Meta, with
# made-up keys kept in secrets.json (live keys and Meta's test number both on). Without it, WhatsApp is off.
if [ "$E2E_WHATSAPP" = "1" ]; then
  node -e 'const f=process.argv[1],c=require("crypto"),s=JSON.parse(require("fs").readFileSync(f,"utf8"));if(!s.whatsappAppSecret){s.whatsappAppId="9"+String(c.randomInt(1e8,9e8));s.whatsappAppSecret=c.randomBytes(16).toString("hex");s.whatsappVerifyToken=c.randomBytes(12).toString("base64url");s.whatsappTokenKey=c.randomBytes(32).toString("base64");s.whatsappTestToken="EAAG"+c.randomBytes(18).toString("base64url");s.whatsappTestNumberId="1"+String(c.randomInt(1e8,9e8));s.whatsappTestWabaId="2"+String(c.randomInt(1e8,9e8));require("fs").writeFileSync(f,JSON.stringify(s,null,2))}' "$SECRETS"
  export WHATSAPP_APP_ID="$(node -p "require('$SECRETS').whatsappAppId")"
  export WHATSAPP_APP_SECRET="$(node -p "require('$SECRETS').whatsappAppSecret")"
  export WHATSAPP_CONFIG_ID="7000000001"
  export WHATSAPP_WEBHOOK_VERIFY_TOKEN="$(node -p "require('$SECRETS').whatsappVerifyToken")"
  export WHATSAPP_TOKEN_KEY="$(node -p "require('$SECRETS').whatsappTokenKey")"
  export WHATSAPP_TEST_TOKEN="$(node -p "require('$SECRETS').whatsappTestToken")"
  export WHATSAPP_TEST_PHONE_NUMBER_ID="$(node -p "require('$SECRETS').whatsappTestNumberId")"
  export WHATSAPP_TEST_WABA_ID="$(node -p "require('$SECRETS').whatsappTestWabaId")"
  export WHATSAPP_API_URL="http://127.0.0.1:${E2E_WHATSAPP_PORT:-8100}"
fi
export APP_ALLOWED_ORIGINS="http://localhost:$WEB_PORT"
export SPRING_JPA_SHOW_SQL=false
RUN_JAR="$DIR/server${E2E_RUN_TAG:-}.jar"
cp "$JAR" "$RUN_JAR"  # its own copy, so a rebuild of the jar never pulls it from under a running server
nohup "$JAVA" -jar "$RUN_JAR" > "$DIR/server${E2E_RUN_TAG:-}.log" 2>&1 &
echo $! > "$DIR/server${E2E_RUN_TAG:-}.pid"
echo "server pid $(cat "$DIR/server${E2E_RUN_TAG:-}.pid") on :$API_PORT"
