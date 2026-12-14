"""Exercise release decisions without writing to GitHub."""

import os
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.tags = [{"name": "RC12", "commit": {"sha": "abc"}}]
        self.page = {
            "tag_name": "RC12", "id": 42, "draft": False, "name": "Litematica-Printer",
            "target_commitish": "master", "assets": [],
        }
        self.pages = [self.page]
        self.files = [Path("wrapper.jar"), Path("jars/version.jar")]
        self.write = Mock()

    def invoke(self, action, release_id=""):
        env = {
            "RELEASE_TAG": "RC12", "GITHUB_SHA": "abc", "GITHUB_REPOSITORY": "owner/repo",
            "RELEASE_ID": release_id,
        }
        with (
            patch.dict(os.environ, env, clear=True),
            patch("sys.argv", ["release.py", action]),
            patch.object(release.subprocess, "check_output", return_value="abc\n"),
            patch.object(release, "github_list", side_effect=[self.tags, self.pages]),
            patch.object(release, "release_files", return_value=self.files),
            patch.object(release.subprocess, "run", self.write),
        ):
            release.main()

    def test_web_release_uploads_only_missing_files(self):
        self.page["assets"] = [{"name": "wrapper.jar", "state": "uploaded"}]
        self.invoke("attach", "42")
        self.write.assert_called_once_with(
            ["gh", "release", "upload", "RC12", "--repo", "owner/repo", self.files[1]], check=True
        )

    def test_completed_release_is_a_no_op_for_both_workflows(self):
        self.page["assets"] = [{"name": p.name, "state": "uploaded"} for p in self.files]
        self.invoke("check")
        self.invoke("publish")
        self.invoke("attach", "42")
        self.write.assert_not_called()

    def test_attach_never_creates_or_replaces_a_release(self):
        draft = dict(self.page, draft=True, name="Hana-RC12", target_commitish="abc")
        for pages in ([], [dict(self.page, id=43)], [draft]):
            self.pages = pages
            for action in ("attach", "publish"):
                with self.assertRaisesRegex(SystemExit, "original published release"):
                    self.invoke(action, "42")
        self.write.assert_not_called()

    def test_published_release_requires_original_tag_and_commit(self):
        for tags in ([], [{"name": "RC12", "commit": {"sha": "def"}}]):
            self.tags = tags
            with self.assertRaises(SystemExit):
                self.invoke("publish")
        self.write.assert_not_called()

    def test_immutable_release_with_missing_files_is_left_untouched(self):
        self.page["immutable"] = True
        with self.assertRaisesRegex(SystemExit, "immutable"):
            self.invoke("publish")
        self.write.assert_not_called()

    def test_incomplete_asset_is_not_overwritten(self):
        self.page["assets"] = [{"name": "wrapper.jar", "state": "starter"}]
        with self.assertRaisesRegex(SystemExit, "incomplete asset"):
            self.invoke("attach", "42")
        self.write.assert_not_called()

    def test_manual_resume_requires_a_matching_workflow_draft(self):
        self.page["draft"] = True
        with self.assertRaisesRegex(SystemExit, "existing draft"):
            self.invoke("publish")
        self.write.assert_not_called()
        self.page.update(name="Hana-RC12", target_commitish="abc")
        self.invoke("publish")
        self.assertEqual([call.args[0][2] for call in self.write.call_args_list], ["upload", "edit"])

    def test_new_releases_still_require_the_next_rc(self):
        with self.assertRaisesRegex(SystemExit, "Expected RC13"):
            release.check_release("RC14", "abc", self.tags, self.pages)
        self.pages = []
        self.invoke("publish")
        self.write.assert_called_once()
        self.assertEqual(self.write.call_args.args[0][:4], ["gh", "release", "create", "RC12"])


if __name__ == "__main__":
    unittest.main()
