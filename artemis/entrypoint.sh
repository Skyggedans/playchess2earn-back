#!/bin/bash
# Entry point of prod's Artemis brokers (docker-compose.prod.yml): the image's
# own /docker-run.sh, plus a second login.
#
# The image creates one user, ARTEMIS_USER, with role `amq`: the STOMP relay's
# system login, which publishes. The relay's client sessions log in as a second
# user, role `pc2e-client`, which may only subscribe (EG-534; the permissions
# are in broker-*.xml). `artemis user add` only talks to a running broker, so
# the user is written into the instance's properties files here, before the
# broker starts.
set -euo pipefail

: "${ARTEMIS_CLIENT_USER:?the STOMP relay client login (STOMP_RELAY_CLIENT_USER)}"
: "${ARTEMIS_CLIENT_PASSWORD:?the STOMP relay client password (STOMP_RELAY_CLIENT_PASS)}"

if [[ "$ARTEMIS_CLIENT_USER" == "$ARTEMIS_USER" ]]; then
    echo "the client login must differ from the system login ($ARTEMIS_USER)" >&2
    exit 1
fi

# Creates the instance and copies etc-override/ over it the first time, then
# runs a harmless command instead of the broker.
/docker-run.sh version > /dev/null

users=etc/artemis-users.properties
roles=etc/artemis-roles.properties

# Once per instance: a restarted container keeps its files, and a changed
# password recreates the container (no data volume), so a fresh instance. The
# stock files end without a newline, hence the leading one.
if ! grep -q "^${ARTEMIS_CLIENT_USER} = " "$users"; then
    hash=$(./bin/artemis mask --hash "$ARTEMIS_CLIENT_PASSWORD" | sed -n 's/^result: //p')

    if [[ -z "$hash" ]]; then
        echo "artemis mask gave no hash for the client password" >&2
        exit 1
    fi

    printf '\n%s = ENC(%s)\n' "$ARTEMIS_CLIENT_USER" "$hash" >> "$users"
    printf '\npc2e-client = %s\n' "$ARTEMIS_CLIENT_USER" >> "$roles"
fi

exec ./bin/artemis "${@:-run}"
