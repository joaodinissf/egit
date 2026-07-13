/*******************************************************************************
 * Copyright (C) 2026, João Dinis Ferreira <hello@joaof.eu> and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.blame;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeNoException;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.egit.ui.Activator;
import org.eclipse.egit.ui.UIPreferences;
import org.eclipse.egit.ui.common.LocalRepositoryTestCase;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.JGitInternalException;
import org.eclipse.jgit.blame.BlameResult;
import org.eclipse.jgit.blame.IgnoreRevsFileException;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for the blame command created by {@link BlameOperation}, in
 * particular its handling of ignore-revs files.
 */
public class BlameOperationTest extends LocalRepositoryTestCase {

	private static final String FILE = "file.txt";

	private Repository repo;

	private RevCommit create;

	private RevCommit reformat;

	@Before
	public void createRepo() throws Exception {
		repo = createLocalTestRepository(REPO1);
		File workingTree = repo.getWorkTree();
		Path file = workingTree.toPath().resolve(FILE);
		try (Git git = new Git(repo)) {
			Files.writeString(file, "line\n");
			git.add().addFilepattern(".").call();
			create = git.commit().setMessage("create").call();

			Files.writeString(file, "line reformatted\n");
			Files.writeString(
					workingTree.toPath().resolve(".git-blame-ignore-revs"),
					"");
			git.add().addFilepattern(".").call();
			reformat = git.commit().setMessage("reformat").call();

			Files.writeString(
					workingTree.toPath().resolve(".git-blame-ignore-revs"),
					reformat.name() + "\n");
			git.add().addFilepattern(".").call();
			git.commit().setMessage("add ignore-revs file").call();
		}
	}

	@After
	public void closeRepo() throws Exception {
		Activator.getDefault().getPreferenceStore()
				.setToDefault(UIPreferences.BLAME_IGNORE_REVS);
		if (repo != null) {
			repo.close();
			repo = null;
		}
	}

	@Test
	public void testIgnoreRevsPreferenceOn() throws Exception {
		// Default is on: the reformat commit listed in
		// .git-blame-ignore-revs is not blamed.
		BlameResult result = BlameOperation
				.createBlameCommand(repo, repo.resolve("HEAD"), FILE).call();
		assertNotNull(result);
		assertEquals(create, result.getSourceCommit(0));
	}

	@Test
	public void testIgnoreRevsPreferenceOff() throws Exception {
		Activator.getDefault().getPreferenceStore()
				.setValue(UIPreferences.BLAME_IGNORE_REVS, false);
		BlameResult result = BlameOperation
				.createBlameCommand(repo, repo.resolve("HEAD"), FILE).call();
		assertNotNull(result);
		assertEquals(reformat, result.getSourceCommit(0));
	}

	@Test
	public void testMissingConfiguredFileFallsBack() throws Exception {
		StoredConfig config = repo.getConfig();
		config.setString(ConfigConstants.CONFIG_BLAME_SECTION, null,
				ConfigConstants.CONFIG_KEY_IGNORE_REVS_FILE,
				"does-not-exist");
		config.save();

		// The command itself fails on the missing configured file, like
		// command line git, with the typed cause...
		try {
			BlameOperation.createBlameCommand(repo, repo.resolve("HEAD"), FILE)
					.call();
			fail("Expected JGitInternalException for missing configured file");
		} catch (JGitInternalException e) {
			assertTrue(e.getCause() instanceof IgnoreRevsFileException);
		}

		// ... and the operation's fallback retries without ignore-revs
		// files and succeeds.
		BlameResult result = BlameOperation.computeBlame(repo,
				repo.resolve("HEAD"), FILE);
		assertNotNull(result);
		assertEquals(reformat, result.getSourceCommit(0));
	}

	@Test
	public void testLinkedWorktreeUsesItsOwnIgnoreRevsFile()
			throws Exception {
		// At the reformat commit the committed .git-blame-ignore-revs is
		// still empty, while the main worktree (at HEAD) lists the
		// reformat. Discovery is keyed on getWorkTree(), so
		// each must use its own: the main worktree ignores the reformat,
		// the linked one does not. Needs a git binary to create the
		// worktree, which JGit cannot do itself.
		File main = repo.getWorkTree();
		File linked = new File(main.getParentFile(), "linked-worktree");
		ProcessBuilder pb = repo.getFS().runInShell("git", //$NON-NLS-1$
				new String[] { "worktree", "add", "--detach",
						linked.getAbsolutePath(), reformat.name() });
		pb.directory(main);
		pb.redirectErrorStream(true);
		int exit;
		try {
			exit = pb.start().waitFor();
		} catch (IOException | InterruptedException e) {
			assumeNoException("git worktree add not available", e);
			return;
		}
		assumeTrue("git worktree add failed", exit == 0);

		try (Repository wt = new FileRepositoryBuilder().setWorkTree(linked)
				.findGitDir(linked).build()) {
			assertEquals(create,
					BlameOperation
							.createBlameCommand(repo, repo.resolve("HEAD"),
									FILE)
							.call().getSourceCommit(0));
			assertEquals(reformat,
					BlameOperation
							.createBlameCommand(wt, wt.resolve("HEAD"), FILE)
							.call().getSourceCommit(0));
		}
	}
}
