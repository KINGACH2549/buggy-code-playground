from pathlib import Path
from fastapi import FastAPI, HTTPException
from fastapi.responses import JSONResponse, PlainTextResponse

app = FastAPI(title="Code Reader Tool")

FILES_DIR = Path(__file__).parent / "code_files"

SUPPORTED_LANGUAGES = {"python", "java", "javascript"}


@app.get("/file", response_class=JSONResponse)
def read_file(language: str, filename: str) -> dict:
    """
    Returns the raw text content of a source file.

    Query params:
      - language: one of python | java | javascript
      - filename: name of the file inside files/<language>/
    """
    language = language.lower()
    if language not in SUPPORTED_LANGUAGES:
        raise HTTPException(
            status_code=400,
            detail=f"Unsupported language '{language}'. Choose from: {', '.join(sorted(SUPPORTED_LANGUAGES))}",
        )

    file_path = (FILES_DIR / language / filename).resolve()

    # Prevent path traversal outside the language directory
    language_dir = (FILES_DIR / language).resolve()
    if not str(file_path).startswith(str(language_dir)):
        raise HTTPException(status_code=400, detail="Invalid filename.")

    if not file_path.exists() or not file_path.is_file():
        raise HTTPException(
            status_code=404,
            detail=f"File '{filename}' not found in '{language}' directory.",
        )

    return {"content":file_path.read_text(encoding="utf-8")}


if __name__ == "__main__":
    import uvicorn
    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=True)
