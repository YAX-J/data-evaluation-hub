"""仅供本机开发联调，直接使用星笺在线公开语料与原检索管道。"""

import hashlib
import json
import os
from contextlib import asynccontextmanager
from pathlib import Path

import httpx
import uvicorn
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, ConfigDict, Field

from app.providers.models import ProviderCapabilities, ProviderConfig
from app.providers.openai_compatible import OpenAICompatibleProvider
from app.rag.corpus import cached_posts, source_mode
from app.rag.pipeline import RetrievalConfig, RetrievalPipeline, build_corpus
from app.rag.public_corpus import document_hash

MODEL = "qwen3-embedding:0.6b"
ORIGIN = "http://127.0.0.1:18201"
LOCK = Path(__file__).resolve().parents[1] / "stellar-dev/dev-v1.lock.json"
EXPECTED = json.loads(LOCK.read_text(encoding="utf-8"))["corpus"]


def public_posts():
    """逐次复核公开可见性与 S7 冻结语料，不接受种子、撤回或版本漂移。"""
    docs = cached_posts()
    fingerprint = sorted((doc.kind, doc.post_id, document_hash(doc)) for doc in docs)
    if hashlib.sha256(json.dumps(fingerprint).encode()).hexdigest() != EXPECTED:
        raise RuntimeError("公开视图与冻结版本不符")
    return [doc for doc in docs if doc.kind == "post"]


def model_digest():
    """记录 Ollama 实际安装的嵌入模型摘要。"""
    with httpx.Client(trust_env=False, timeout=5) as client:
        response = client.get(ORIGIN + "/api/tags")
        response.raise_for_status()
        return next(row["digest"] for row in response.json()["models"] if row["name"] == MODEL)


@asynccontextmanager
async def lifespan(app):
    if source_mode() != "online" or os.getenv("MYSQL_HOST") not in ("localhost", "127.0.0.1"):
        raise RuntimeError("仅允许本机在线语料")
    if os.getenv("CONTENT_SERVICE_URL") != "http://127.0.0.1:8102":
        raise RuntimeError("需要本机星笺内容服务")
    posts = public_posts()
    chunks = build_corpus(posts)
    embedder = OpenAICompatibleProvider(ProviderConfig(
        role="embedding", provider="openai_compatible", base_url=ORIGIN + "/v1", model=MODEL,
        api_key="ollama", dimension=1024, timeout_ms=60000, capabilities=ProviderCapabilities(embedding=True),
    ))
    app.state.digest = model_digest()
    app.state.posts = len(posts)
    app.state.chunks = len(chunks)
    app.state.engines = {}
    app.state.counts = {}
    for strategy in ("sparse", "hybrid"):
        dense = strategy == "hybrid"
        engine = RetrievalPipeline(corpus=chunks, config=RetrievalConfig(enable_dense=dense),
                                   embedder=embedder if dense else None)
        await engine.prepare()
        app.state.engines[strategy] = engine
        app.state.counts[strategy] = 0
    try:
        yield
    finally:
        await embedder.aclose()


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


class Query(BaseModel):
    """拒收参考答案、来源和其他额外字段。"""

    model_config = ConfigDict(extra="forbid", strict=True)
    question: str = Field(min_length=1, max_length=4096)
    topK: int = Field(ge=1, le=30)


@app.get("/health")
def health():
    public_posts()
    if model_digest() != app.state.digest:
        raise HTTPException(503)
    return {"corpus": EXPECTED, "model": MODEL, "digest": app.state.digest,
            "posts": app.state.posts, "chunks": app.state.chunks, "calls": app.state.counts,
            "embeddingCalls": app.state.engines["hybrid"].embed_calls}


@app.post("/{strategy}")
async def retrieve(strategy: str, query: Query):
    engine = app.state.engines.get(strategy)
    if engine is None:
        raise HTTPException(404)
    try:
        public_posts()
        if strategy == "hybrid" and model_digest() != app.state.digest:
            raise HTTPException(503)
        outcome = await engine.retrieve(query.question, top_k=query.topK)
        public_posts()
    except Exception:
        raise HTTPException(503, "检索不可用") from None
    app.state.counts[strategy] += 1
    return {"retrievedPosts": outcome.posts}


if __name__ == "__main__":
    uvicorn.run(app, host="127.0.0.1", port=55906, access_log=False)
