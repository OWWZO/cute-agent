# -*- coding: utf-8 -*-
import unittest

from cute_tool.tool.document_fetch.url_router import (
    DocumentRoute,
    classify_document_url,
    detected_type_for_url,
)


class DocumentUrlRouterTest(unittest.TestCase):
    def test_should_detect_pdf_suffix_and_path_segment(self):
        cases = (
            "https://example.com/report.pdf",
            "https://arxiv.org/pdf/2401.12345",
            "https://example.com/pdfs/2401.12345",
            "https://example.com/export?format=pdf",
            "https://example.com/download?file=report.pdf",
            "https://example.com/download?filename=report.PDF",
            "https://example.com/download?response-content-disposition=attachment%3B%20filename%3Dreport.pdf",
            "https://example.com/download?response-content-disposition=attachment%3B%20filename%2A%3DUTF-8%27%27report.pdf",
        )
        for url in cases:
            with self.subTest(url=url):
                self.assertEqual(DocumentRoute.PDF, classify_document_url(url))

    def test_should_not_treat_pdf_substrings_as_pdf(self):
        cases = (
            "https://example.com/pdf-editor",
            "https://example.com/blog/pdf-to-word",
            "https://example.com/pdf.js/viewer.html",
            "https://example.com/search?q=pdf",
            "https://pdf.example.com/article",
        )
        for url in cases:
            with self.subTest(url=url):
                self.assertEqual(
                    DocumentRoute.HTML_OR_TEXT, classify_document_url(url)
                )

    def test_should_detect_office_suffix_and_query(self):
        cases = (
            ("https://example.com/files/report.docx", DocumentRoute.DOCX),
            ("https://example.com/files/budget.xlsx", DocumentRoute.XLSX),
            ("https://example.com/files/deck.pptx", DocumentRoute.PPTX),
            ("https://example.com/files/report.doc", DocumentRoute.DOC),
            ("https://example.com/files/budget.xls", DocumentRoute.XLS),
            ("https://example.com/files/deck.ppt", DocumentRoute.PPT),
            ("https://example.com/export?format=docx", DocumentRoute.DOCX),
            ("https://example.com/export?type=xlsx", DocumentRoute.XLSX),
            ("https://example.com/download?file=deck.pptx", DocumentRoute.PPTX),
        )
        for url, expected in cases:
            with self.subTest(url=url):
                self.assertEqual(expected, classify_document_url(url))

    def test_should_detect_csv_and_legacy_query(self):
        cases = (
            ("https://example.com/files/data.csv", DocumentRoute.CSV),
            ("https://example.com/files/data.tsv", DocumentRoute.CSV),
            ("https://example.com/export?format=csv", DocumentRoute.CSV),
            ("https://example.com/download?file=data.csv", DocumentRoute.CSV),
            ("https://example.com/download?file=report.doc", DocumentRoute.DOC),
            ("https://example.com/download?file=budget.xls", DocumentRoute.XLS),
        )
        for url, expected in cases:
            with self.subTest(url=url):
                self.assertEqual(expected, classify_document_url(url))

    def test_should_return_detected_type_for_provider_errors(self):
        self.assertEqual(
            "pdf", detected_type_for_url("https://arxiv.org/pdf/2401.12345")
        )
        self.assertEqual(
            "docx", detected_type_for_url("https://example.com/report.docx")
        )
        self.assertEqual(
            "csv", detected_type_for_url("https://example.com/data.csv")
        )

    def test_should_default_to_html_or_text(self):
        self.assertEqual(
            DocumentRoute.HTML_OR_TEXT,
            classify_document_url("https://example.com/article"),
        )
        self.assertEqual(
            DocumentRoute.HTML_OR_TEXT,
            classify_document_url("https://example.com/download?id=123"),
        )


if __name__ == "__main__":
    unittest.main()
