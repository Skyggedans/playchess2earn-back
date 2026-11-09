#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="${MODULITH_ENV_FILE:-$ROOT_DIR/.env}"

if [[ -f "$ENV_FILE" ]]; then
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line#"${line%%[![:space:]]*}"}"
    line="${line%"${line##*[![:space:]]}"}"

    if [[ -z "$line" || "$line" == \#* || "$line" != *=* ]]; then
      continue
    fi

    name="${line%%=*}"
    value="${line#*=}"
    name="${name%"${name##*[![:space:]]}"}"
    value="${value#"${value%%[![:space:]]*}"}"
    value="${value%"${value##*[![:space:]]}"}"

    if [[ "$value" == \"*\" && "$value" == *\" ]]; then
      value="${value:1:${#value}-2}"
    elif [[ "$value" == \'*\' && "$value" == *\' ]]; then
      value="${value:1:${#value}-2}"
    fi

    if [[ "$name" =~ ^[A-Za-z_][A-Za-z0-9_]*$ && -z "${!name:-}" ]]; then
      export "$name=$value"
    fi
  done < "$ENV_FILE"
fi

DOCS_DIR="${MODULITH_DOCS_DIR:-$ROOT_DIR/build/spring-modulith-docs}"
RENDER_DIR="${MODULITH_RENDER_DIR:-$ROOT_DIR/build/modulith-docs-rendered}"
PAGE_TITLE="${CONFLUENCE_PAGE_TITLE:-Modulith Architecture}"
SKIP_GENERATION="${MODULITH_SKIP_GENERATION:-false}"

required_env=(
  CONFLUENCE_BASE_URL
  CONFLUENCE_EMAIL
  CONFLUENCE_API_TOKEN
  CONFLUENCE_SPACE_KEY
)

for name in "${required_env[@]}"; do
  if [[ -z "${!name:-}" ]]; then
    echo "Missing required environment variable: $name" >&2
    exit 1
  fi
done

for command in curl jq asciidoctor; do
  if ! command -v "$command" >/dev/null 2>&1; then
    echo "Missing required command: $command" >&2
    exit 1
  fi
done

if ! ruby -e 'require "asciidoctor-diagram"; require "asciidoctor-diagram/plantuml/classpath"' >/dev/null 2>&1; then
  echo "asciidoctor-diagram and asciidoctor-diagram-plantuml are required. Install both gems in CI." >&2
  exit 1
fi

CONFLUENCE_BASE_URL="${CONFLUENCE_BASE_URL%/}"
AUTH_ARGS=(-u "$CONFLUENCE_EMAIL:$CONFLUENCE_API_TOKEN")

api_get() {
  curl --fail --silent --show-error "${AUTH_ARGS[@]}" "$CONFLUENCE_BASE_URL$1"
}

api_post_json() {
  local path="$1"
  local payload="$2"

  curl --fail --silent --show-error "${AUTH_ARGS[@]}" \
    -H "Content-Type: application/json" \
    -X POST \
    --data-binary @- \
    "$CONFLUENCE_BASE_URL$path" <<<"$payload"
}

api_put_json() {
  local path="$1"
  local payload="$2"

  curl --fail --silent --show-error "${AUTH_ARGS[@]}" \
    -H "Content-Type: application/json" \
    -X PUT \
    --data-binary @- \
    "$CONFLUENCE_BASE_URL$path" <<<"$payload"
}

if [[ "$SKIP_GENERATION" != "true" ]]; then
  "$ROOT_DIR/gradlew" generateModulithDocs
fi

if [[ ! -f "$DOCS_DIR/all-docs.adoc" ]]; then
  echo "Missing generated Modulith docs: $DOCS_DIR/all-docs.adoc" >&2
  exit 1
fi

if [[ "$RENDER_DIR" == "/" || "$RENDER_DIR" == "$ROOT_DIR" ]]; then
  echo "Unsafe MODULITH_RENDER_DIR: $RENDER_DIR" >&2
  exit 1
fi

rm -rf "$RENDER_DIR"
mkdir -p "$RENDER_DIR"

asciidoctor \
  --require asciidoctor-diagram \
  --failure-level ERROR \
  --backend html5 \
  --destination-dir "$RENDER_DIR" \
  --attribute imagesdir=. \
  --attribute imagesoutdir="$RENDER_DIR" \
  --out-file modulith-docs.html \
  "$DOCS_DIR/all-docs.adoc"

while IFS= read -r file; do
  ruby -0777 -i -pe 'gsub(/<\?plantuml(?:-src)?\b.*?\?>/m, "")' "$file"
done < <(find "$RENDER_DIR" -type f -name '*.svg' | sort)

rendered_page_body="$(ruby -0777 -e '
  html = STDIN.read
  body = html[/<div id="content">\s*(.*?)\s*<\/div>\s*(?:<div id="footer">|<\/body>)/m, 1]
  abort "Could not extract rendered AsciiDoc content" unless body

  body.gsub!(/<colgroup>.*?<\/colgroup>/m, "")
  body.gsub!(%r{<img\s+[^>]*src=["'\'']\.?/([^"'\'']+)["'\''][^>]*>}i) do
    filename = Regexp.last_match(1)
    %Q(<ac:image ac:align="center" ac:layout="center"><ri:attachment ri:filename="#{filename}" /></ac:image>)
  end

  puts body
' < "$RENDER_DIR/modulith-docs.html")"

page_id="${CONFLUENCE_PAGE_ID:-}"

if [[ -z "$page_id" ]]; then
  search_response="$(api_get "/rest/api/content?spaceKey=$(jq -rn --arg value "$CONFLUENCE_SPACE_KEY" '$value|@uri')&title=$(jq -rn --arg value "$PAGE_TITLE" '$value|@uri')&expand=version")"
  page_id="$(jq -r '.results[0].id // empty' <<<"$search_response")"
fi

if [[ -z "$page_id" ]]; then
  create_payload="$(jq -n \
    --arg space "$CONFLUENCE_SPACE_KEY" \
    --arg title "$PAGE_TITLE" \
    --arg body "<p>Initial Modulith documentation page. The publishing script will update this page with generated attachments.</p>" \
    --arg parent "${CONFLUENCE_PARENT_PAGE_ID:-}" \
    '{
      type: "page",
      title: $title,
      space: {key: $space},
      body: {storage: {value: $body, representation: "storage"}}
    } + (if $parent == "" then {} else {ancestors: [{id: $parent}]} end)')"
  create_response="$(api_post_json "/rest/api/content" "$create_payload")"
  page_id="$(jq -r '.id' <<<"$create_response")"
fi

upload_attachment() {
  local file="$1"
  local filename
  local attachment_response
  local attachment_id
  local file_part

  filename="$(basename "$file")"
  # Atlassian's edge answers any image/svg+xml part with an empty 400, and curl labels .svg
  # parts that way by default. Confluence stores the type it infers from the filename, so
  # SVGs still land as image/svg+xml and render in <ac:image>.
  file_part="file=@$file;filename=$filename;type=application/octet-stream"
  attachment_response="$(api_get "/rest/api/content/$page_id/child/attachment?filename=$(jq -rn --arg value "$filename" '$value|@uri')")"
  attachment_id="$(jq -r '.results[0].id // empty' <<<"$attachment_response")"

  if [[ -n "$attachment_id" ]]; then
    curl --fail --silent --show-error "${AUTH_ARGS[@]}" \
      -X POST \
      -H "X-Atlassian-Token: no-check" \
      -F "$file_part" \
      -F "minorEdit=true" \
      "$CONFLUENCE_BASE_URL/rest/api/content/$page_id/child/attachment/$attachment_id/data" >/dev/null
  else
    curl --fail --silent --show-error "${AUTH_ARGS[@]}" \
      -X POST \
      -H "X-Atlassian-Token: no-check" \
      -F "$file_part" \
      -F "minorEdit=true" \
      "$CONFLUENCE_BASE_URL/rest/api/content/$page_id/child/attachment" >/dev/null
  fi
}

upload_attachment "$RENDER_DIR/modulith-docs.html"
upload_attachment "$DOCS_DIR/all-docs.adoc"

while IFS= read -r file; do
  upload_attachment "$file"
done < <(find "$DOCS_DIR" -maxdepth 1 -type f -name '*.puml' | sort)

while IFS= read -r file; do
  upload_attachment "$file"
done < <(find "$RENDER_DIR" -type f \( -name '*.svg' -o -name '*.png' \) | sort)

build_link() {
  local filename="$1"
  local text="$2"

  printf '<ac:link><ri:attachment ri:filename="%s" /><ac:plain-text-link-body><![CDATA[%s]]></ac:plain-text-link-body></ac:link>' "$filename" "$text"
}

git_commit="${GIT_COMMIT:-}"
if [[ -z "$git_commit" ]] && command -v git >/dev/null 2>&1; then
  git_commit="$(git -C "$ROOT_DIR" rev-parse --short HEAD 2>/dev/null || true)"
fi

generated_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
full_docs_link="$(build_link "modulith-docs.html" "Open rendered HTML documentation")"
source_link="$(build_link "all-docs.adoc" "Open generated AsciiDoc source")"

page_body="$(cat <<HTML
<h1>Modulith Architecture</h1>
<p>This page is generated from Spring Modulith documentation artifacts in CI.</p>
<table>
  <tbody>
    <tr><th>Generated at</th><td>$generated_at</td></tr>
    <tr><th>Git commit</th><td>${git_commit:-unknown}</td></tr>
    <tr><th>HTML artifact</th><td>$full_docs_link</td></tr>
    <tr><th>AsciiDoc source</th><td>$source_link</td></tr>
  </tbody>
</table>
$rendered_page_body
HTML
)"

current_page="$(api_get "/rest/api/content/$page_id?expand=version,title")"
current_version="$(jq -r '.version.number' <<<"$current_page")"
next_version="$((current_version + 1))"

update_payload="$(jq -n \
  --arg id "$page_id" \
  --arg title "$PAGE_TITLE" \
  --rawfile body <(printf '%s' "$page_body") \
  --argjson version "$next_version" \
  '{
    id: $id,
    type: "page",
    title: $title,
    version: {number: $version, minorEdit: true},
    body: {storage: {value: $body, representation: "storage"}}
  }')"

api_put_json "/rest/api/content/$page_id" "$update_payload" >/dev/null

echo "Published Modulith documentation to Confluence page $page_id: $CONFLUENCE_BASE_URL/pages/viewpage.action?pageId=$page_id"
