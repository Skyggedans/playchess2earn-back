#!/bin/bash
# Entry point of prod's Artemis brokers (docker-compose.prod.yml): the image's
# own /docker-run.sh, then the broker's configuration and logins applied on
# every start.
#
# Two logins (EG-534). ARTEMIS_USER, role `amq`, is the STOMP relay's system
# login, which publishes. ARTEMIS_CLIENT_USER, role `pc2e-client`, is the login
# of the relay's client sessions, which may only subscribe (the permissions are
# in broker-*.xml).
#
# The instance lives in the image's anonymous volume (VOLUME
# /var/lib/artemis-instance), which compose carries over to a recreated
# container. /docker-run.sh copies etc-override/ and writes the user only when
# it creates the instance, so a changed broker.xml or password would never
# reach a broker created before it. Both are written here instead, on every
# start. `artemis user add` only talks to a running broker, so the logins go
# straight into the properties files.
set -euo pipefail

: "${ARTEMIS_USER:?the STOMP relay system login (STOMP_RELAY_USER)}"
: "${ARTEMIS_PASSWORD:?the STOMP relay system password (STOMP_RELAY_PASS)}"
: "${ARTEMIS_CLIENT_USER:?the STOMP relay client login (STOMP_RELAY_CLIENT_USER)}"
: "${ARTEMIS_CLIENT_PASSWORD:?the STOMP relay client password (STOMP_RELAY_CLIENT_PASS)}"

if [[ "$ARTEMIS_CLIENT_USER" == "$ARTEMIS_USER" ]]; then
    echo "the client login must differ from the system login ($ARTEMIS_USER)" >&2
    exit 1
fi

# Creates the instance the first time, then runs a harmless command instead of
# the broker.
/docker-run.sh version > /dev/null

cp etc-override/* etc/

hashed() {
    local hash
    hash="$(./bin/artemis mask --hash "$1" | sed -n 's/^result: //p')"
    [[ -n "$hash" ]] || { echo "artemis mask gave no hash" >&2; exit 1; }
    printf 'ENC(%s)' "$hash"
}

system_password="$(hashed "$ARTEMIS_PASSWORD")"
client_password="$(hashed "$ARTEMIS_CLIENT_PASSWORD")"

printf '%s = %s\n%s = %s\n' \
    "$ARTEMIS_USER" "$system_password" "$ARTEMIS_CLIENT_USER" "$client_password" > etc/artemis-users.properties
printf 'amq = %s\npc2e-client = %s\n' "$ARTEMIS_USER" "$ARTEMIS_CLIENT_USER" > etc/artemis-roles.properties

exec ./bin/artemis "${@:-run}"
