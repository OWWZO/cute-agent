# -*- coding: utf-8 -*-
import asyncio
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
from sqlmodel import SQLModel

import cute_tool.db.file_table_op as file_table_op
from cute_tool.db.file_table import FileInfo
from cute_tool.db.file_table_op import FileInfoOp


class FileInfoSuffixQueryTest(unittest.TestCase):
    def test_should_scope_by_request_and_escape_like_wildcards(self):
        async def scenario():
            with tempfile.TemporaryDirectory(prefix="file-info-query-") as temp_dir:
                engine = create_async_engine(
                    f"sqlite+aiosqlite:///{Path(temp_dir) / 'test.db'}"
                )
                async with engine.begin() as connection:
                    await connection.run_sync(SQLModel.metadata.create_all)
                session_factory = async_sessionmaker(engine)
                async with session_factory() as session:
                    session.add_all(
                        [
                            FileInfo(
                                file_id="a-exact",
                                filename="assets/x.png",
                                file_path="/a1",
                                description=None,
                                file_size=1,
                                status=1,
                                request_id="req-a",
                            ),
                            FileInfo(
                                file_id="a-nested",
                                filename="other/assets/x.png",
                                file_path="/a2",
                                description=None,
                                file_size=1,
                                status=1,
                                request_id="req-a",
                            ),
                            FileInfo(
                                file_id="a-underscore",
                                filename="assets/a_b.png",
                                file_path="/a3",
                                description=None,
                                file_size=1,
                                status=1,
                                request_id="req-a",
                            ),
                            FileInfo(
                                file_id="a-wildcard",
                                filename="assets/axb.png",
                                file_path="/a4",
                                description=None,
                                file_size=1,
                                status=1,
                                request_id="req-a",
                            ),
                            FileInfo(
                                file_id="b-exact",
                                filename="assets/x.png",
                                file_path="/b1",
                                description=None,
                                file_size=1,
                                status=1,
                                request_id="req-b",
                            ),
                        ]
                    )
                    await session.commit()

                try:
                    with patch.object(
                        file_table_op, "async_session_local", session_factory
                    ):
                        exact = await FileInfoOp.get_by_request_id_and_filename(
                            "req-a", "assets/x.png"
                        )
                        self.assertEqual("a-exact", exact.file_id)

                        nested = await FileInfoOp.find_by_request_id_and_filename_suffix(
                            "req-a", "assets/x.png"
                        )
                        self.assertEqual(
                            {"a-exact", "a-nested"},
                            {row.file_id for row in nested},
                        )

                        other_request = await FileInfoOp.get_by_request_id_and_filename(
                            "req-b", "assets/x.png"
                        )
                        self.assertEqual("b-exact", other_request.file_id)

                        isolated = await FileInfoOp.find_by_request_id_and_filename_suffix(
                            "req-a", "b-only.png"
                        )
                        self.assertEqual([], isolated)

                        escaped = await FileInfoOp.find_by_request_id_and_filename_suffix(
                            "req-a", "assets/a_b.png"
                        )
                        self.assertEqual(
                            ["a-underscore"],
                            [row.file_id for row in escaped],
                        )
                finally:
                    await engine.dispose()

        asyncio.run(scenario())
