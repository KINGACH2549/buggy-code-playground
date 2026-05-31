# Code Reader Tool

A FastAPI backend that serves source file contents by language and filename.

## Project Structure

```
Code Reader Tool/
├── pyproject.toml
├── main.py
└── files/
    ├── python/
    ├── java/
    └── javascript/
```

## Setup

Dependencies are managed with [Poetry](https://python-poetry.org/). A `.venv` is expected at the project root.

Install dependencies into the existing venv:

```bash
.venv/bin/pip install fastapi "uvicorn[standard]"
```

Or with Poetry (if configured to use the local venv):

```bash
poetry install
```

## Running the Server

```bash
.venv/bin/python main.py
```

The server starts at `http://localhost:8000` with hot-reload enabled.

## API

### `GET /file`

Returns the raw text content of a source file.

| Query param | Required | Description |
|-------------|----------|-------------|
| `language`  | Yes      | `python`, `java`, or `javascript` |
| `filename`  | Yes      | Name of the file inside `files/<language>/` |

**Example requests:**

```bash
curl "http://localhost:8000/file?language=python&filename=dummy.py"
curl "http://localhost:8000/file?language=java&filename=dummy.java"
curl "http://localhost:8000/file?language=javascript&filename=dummy.js"
```

**Success response:** `200 OK` — plain text file content

**Error responses:**

| Status | Reason |
|--------|--------|
| `400`  | Unsupported language or invalid filename (path traversal attempt) |
| `404`  | File not found in the specified language directory |

## Interactive Docs

FastAPI provides auto-generated docs at:

- Swagger UI: `http://localhost:8000/docs`
- ReDoc: `http://localhost:8000/redoc`

## Adding Files

Drop any source file into the matching language subdirectory and it becomes immediately available — no server restart needed.

```
files/python/my_script.py
files/java/MyClass.java
files/javascript/app.js
```
