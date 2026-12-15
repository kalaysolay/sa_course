import asyncio
import json
import sqlite3
import sys
from pathlib import Path
from typing import Literal

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.server.fastmcp import FastMCP
from mcp.types import Implementation

server = FastMCP("compliance-l63")


@server.tool()
def read_registry(snapshot: Literal["L63"]) -> str:
    """Прочитать полный реестр на учебном снимке урока 63."""
    query = """
        WITH requests(request_id, employee_name) AS (
            VALUES (101,'Анна'), (102,'Борис'), (103,'Вера'), (104,'Глеб')
        ), checks(check_id, request_id, result) AS (
            VALUES (501,101,'passed'), (502,101,'failed'), (503,102,'passed')
        )
        SELECT r.request_id, r.employee_name, c.check_id, c.result
        FROM requests AS r LEFT JOIN checks AS c ON r.request_id = c.request_id
        ORDER BY r.request_id, c.check_id
    """
    db = sqlite3.connect(":memory:")
    try:
        rows = db.execute(query).fetchall()
    finally:
        db.close()
    return json.dumps(rows, ensure_ascii=False)


async def read_once():
    params = StdioServerParameters(
        command=sys.executable, args=[str(Path(__file__).resolve()), "server"]
    )
    client = Implementation(name="m10-reader", version="1.0")
    async with stdio_client(params) as (reader, writer):
        async with ClientSession(reader, writer, client_info=client) as session:
            hello = await session.initialize()
            print(hello.protocolVersion, hello.serverInfo.name, hello.serverInfo.version)
            listing = await session.list_tools()
            print([(tool.name, tool.inputSchema) for tool in listing.tools])
            response = await session.call_tool("read_registry", {"snapshot": "L63"})
            print(response.model_dump_json(exclude_none=True))
            if response.isError:
                raise RuntimeError("Инструмент вернул ошибку чтения")


if __name__ == "__main__":
    if sys.argv[1:] == ["server"]:
        server.run(transport="stdio")
    else:
        asyncio.run(read_once())
