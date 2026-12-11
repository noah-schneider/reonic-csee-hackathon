FROM caddy:2-alpine
COPY Caddyfile /etc/caddy/Caddyfile
CMD ["sh", "-ec", "test -n \"$API_PASSWORD\"; HASH=$(printf %s \"$API_PASSWORD\" | caddy hash-password); export HASH; unset API_PASSWORD; exec caddy run --config /etc/caddy/Caddyfile"]
