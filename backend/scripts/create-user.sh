#!/usr/bin/env bash
# Create a Saathi login (there is no registration page).
#
#   DATABASE_URL=jdbc:postgresql://localhost:5432/saathi DATABASE_USER=saathi DATABASE_PASSWORD=... \
#     backend/scripts/create-user.sh --email kamla@example.com --name "Kamla Devi"
#
# The password is asked for twice without echo and passed to the backend on stdin,
# never as an argument.
set -euo pipefail

if [[ $# -lt 2 ]]; then
  echo "Usage: $0 --email <email> [--name <display name>]" >&2
  exit 2
fi

read -r -s -p "Password: " password; echo
read -r -s -p "Repeat password: " repeat; echo
if [[ "$password" != "$repeat" ]]; then
  echo "Passwords do not match." >&2
  exit 1
fi

# Gradle's --args takes one string; quote each argument (single quotes removed from values).
args="create-user"
for arg in "$@"; do
  args+=" '${arg//\'/}'"
done

cd "$(dirname "$0")/../.."
printf '%s\n' "$password" | ./gradlew -q --console=plain :backend:run --args="$args"
