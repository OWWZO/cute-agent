from cute_tool.model.document import Doc
from cute_tool.util.file_util import truncate_files


def test_truncate_files_keeps_doc_metadata_without_passing_top_level_fields_to_doc():
    doc = Doc(
        doc_type="web_page",
        content="0123456789",
        title="OpenAI blog",
        link="https://openai.com/index/example/",
        data={"publishedDate": "2026-12-18", "author": "OpenAI", "dateScopeMatch": "inside"},
        unique_id="doc-1",
    )

    truncated = truncate_files([doc], max_tokens=5)

    assert len(truncated) == 1
    result = truncated[0]
    assert isinstance(result, Doc)
    assert result.content == "01234"
    assert result.unique_id == "doc-1"
    assert result.data["publishedDate"] == "2026-12-18"
    assert result.data["author"] == "OpenAI"
    assert result.data["dateScopeMatch"] == "inside"
