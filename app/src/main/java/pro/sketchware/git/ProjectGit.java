package pro.sketchware.git;

import org.eclipse.jgit.api.CheckoutCommand;
import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.PullResult;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Git operations on the working tree of a project ({@link GitProjectFiles}), with JGit. HTTPS remotes only.
 * Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class ProjectGit {

    public static final class Change {
        public final String path;
        /** A added, M modified, D deleted, C conflict */
        public final char type;

        Change(String path, char type) {
            this.path = path;
            this.type = type;
        }
    }

    public static final class CommitInfo {
        public String id;
        public String shortId;
        public String message;
        public String author;
        public long time;
        public int parents;
    }

    public static final class FileDiff {
        public String path;
        /** A / M / D / R */
        public char type;
        public String patch;
    }

    public static final class Outcome {
        public boolean ok;
        public boolean changedFiles;
        public final List<String> conflicts = new ArrayList<>();
        public String message = "";
    }

    /** {@link #workingDiff} of a binary file. */
    public static final String BINARY = "\u0000binary";

    private final File workTree;

    public ProjectGit(File workTree) {
        this.workTree = workTree;
    }

    public File workTree() {
        return workTree;
    }

    public boolean exists() {
        return new File(workTree, ".git").isDirectory();
    }

    public Git open() throws IOException {
        return Git.open(workTree);
    }

    /** Creates the repository (branch "main") with a README and .gitattributes. */
    public void init() throws Exception {
        workTree.mkdirs();
        try (Git git = Git.init().setDirectory(workTree).setInitialBranch("main").call()) {
            configureForAndroid(git.getRepository());
            File readme = new File(workTree, "README.md");
            if (!readme.exists()) {
                Files.write(readme.toPath(), ("# Sketchware project\n\n"
                        + "Created with Sketchware Arena (Design → Git).\n\n"
                        + "- `project` - project settings (name, package, version, colors)\n"
                        + "- `data/logic`, `data/view`, `data/file`, `data/library`, `data/resource` - screens, blocks and"
                        + " settings as plain text, so Git can show and merge the changes\n"
                        + "- `data/files/` - Java / Kotlin files, resources, assets, ...\n"
                        + "- `resources/` - images, sounds, fonts and icons\n\n"
                        + "Clone it in Sketchware Arena: Projects → Import → Clone a Git repository.\n").getBytes(StandardCharsets.UTF_8));
            }
            File attributes = new File(workTree, ".gitattributes");
            if (!attributes.exists()) {
                Files.write(attributes.toPath(), ("* text=auto\n*.png binary\n*.jpg binary\n*.webp binary\n*.gif binary\n"
                        + "*.ttf binary\n*.otf binary\n*.mp3 binary\n*.ogg binary\n*.wav binary\n*.jar binary\n*.aar binary\n"
                        + "*.so binary\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    // ------------------------------------------------------------------ state

    public String branch() throws IOException {
        try (Git git = open()) {
            return git.getRepository().getBranch();
        }
    }

    public boolean hasCommits() throws IOException {
        try (Git git = open()) {
            return git.getRepository().resolve(Constants.HEAD) != null;
        }
    }

    public boolean isMerging() throws IOException {
        try (Git git = open()) {
            RepositoryState state = git.getRepository().getRepositoryState();
            return state == RepositoryState.MERGING || state == RepositoryState.MERGING_RESOLVED;
        }
    }

    public List<Change> status() throws Exception {
        try (Git git = open()) {
            Status s = git.status().call();
            Map<String, Character> map = new LinkedHashMap<>();
            for (String p : s.getUntracked()) map.put(p, 'A');
            for (String p : s.getAdded()) map.put(p, 'A');
            for (String p : s.getModified()) map.put(p, 'M');
            for (String p : s.getChanged()) map.put(p, 'M');
            for (String p : s.getMissing()) map.put(p, 'D');
            for (String p : s.getRemoved()) map.put(p, 'D');
            for (String p : s.getConflicting()) map.put(p, 'C');
            List<Change> out = new ArrayList<>();
            for (String p : new TreeSet<>(map.keySet())) out.add(new Change(p, map.get(p)));
            return out;
        }
    }

    public List<String> conflicts() throws Exception {
        try (Git git = open()) {
            return new ArrayList<>(new TreeSet<>(git.status().call().getConflicting()));
        }
    }

    /** {ahead, behind} of the current branch and its upstream, null without upstream. */
    public int[] aheadBehind() throws IOException {
        try (Git git = open()) {
            Repository repo = git.getRepository();
            BranchTrackingStatus status = BranchTrackingStatus.of(repo, repo.getBranch());
            return status == null ? null : new int[]{status.getAheadCount(), status.getBehindCount()};
        }
    }

    // ------------------------------------------------------------------ commit / history

    /** Stages everything (new, changed, deleted files) and commits. Returns the commit id, null if nothing changed. */
    public String commit(String message, String name, String email) throws Exception {
        try (Git git = open()) {
            git.add().addFilepattern(".").call();
            git.add().addFilepattern(".").setUpdate(true).call();
            Repository repo = git.getRepository();
            boolean merging = repo.getRepositoryState() == RepositoryState.MERGING_RESOLVED
                    || repo.getRepositoryState() == RepositoryState.MERGING;
            if (!merging && repo.resolve(Constants.HEAD) != null && git.status().call().isClean()) return null;
            PersonIdent ident = new PersonIdent(name, email);
            RevCommit c = git.commit().setMessage(message).setAuthor(ident).setCommitter(ident).call();
            return c.getName();
        }
    }

    public List<CommitInfo> log(int max) throws Exception {
        List<CommitInfo> out = new ArrayList<>();
        try (Git git = open()) {
            if (git.getRepository().resolve(Constants.HEAD) == null) return out;
            for (RevCommit c : git.log().setMaxCount(max).call()) {
                CommitInfo info = new CommitInfo();
                info.id = c.getName();
                info.shortId = c.getName().substring(0, 7);
                info.message = c.getFullMessage().trim();
                info.author = c.getAuthorIdent().getName();
                info.time = c.getCommitTime() * 1000L;
                info.parents = c.getParentCount();
                out.add(info);
            }
        }
        return out;
    }

    /** What a commit changed (against its first parent). */
    public List<FileDiff> commitDiff(String commitId) throws Exception {
        try (Git git = open(); RevWalk walk = new RevWalk(git.getRepository())) {
            Repository repo = git.getRepository();
            RevCommit commit = walk.parseCommit(repo.resolve(commitId));
            AbstractTreeIterator newTree = treeParser(repo, commit.getTree().getId());
            AbstractTreeIterator oldTree = commit.getParentCount() > 0
                    ? treeParser(repo, walk.parseCommit(commit.getParent(0).getId()).getTree().getId())
                    : new EmptyTreeIterator();
            return diff(repo, oldTree, newTree, null);
        }
    }

    /** Uncommitted changes of one file (HEAD → working tree). */
    public String workingDiff(String path) throws Exception {
        try (Git git = open()) {
            Repository repo = git.getRepository();
            ObjectId head = repo.resolve("HEAD^{tree}");
            File file = new File(workTree, path);
            String old = "";
            if (head != null) {
                try (TreeWalk tw = TreeWalk.forPath(repo, path, head)) {
                    if (tw != null) {
                        byte[] bytes = repo.open(tw.getObjectId(0)).getBytes();
                        if (RawText.isBinary(bytes)) return BINARY;
                        old = new String(bytes, StandardCharsets.UTF_8);
                    }
                }
            }
            byte[] nowBytes = file.isFile() ? Files.readAllBytes(file.toPath()) : new byte[0];
            if (RawText.isBinary(nowBytes)) return BINARY;
            return TextDiff.unified(path, old, new String(nowBytes, StandardCharsets.UTF_8));
        }
    }

    private static AbstractTreeIterator treeParser(Repository repo, ObjectId tree) throws IOException {
        CanonicalTreeParser parser = new CanonicalTreeParser();
        try (ObjectReader reader = repo.newObjectReader()) {
            parser.reset(reader, tree);
        }
        return parser;
    }

    private static List<FileDiff> diff(Repository repo, AbstractTreeIterator a, AbstractTreeIterator b, String path) throws IOException {
        List<FileDiff> out = new ArrayList<>();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DiffFormatter formatter = new DiffFormatter(bytes)) {
            formatter.setRepository(repo);
            formatter.setDiffComparator(RawTextComparator.DEFAULT);
            formatter.setDetectRenames(true);
            if (path != null) formatter.setPathFilter(PathFilter.create(path));
            for (DiffEntry entry : formatter.scan(a, b)) {
                bytes.reset();
                formatter.format(entry);
                FileDiff d = new FileDiff();
                d.path = entry.getChangeType() == DiffEntry.ChangeType.DELETE ? entry.getOldPath() : entry.getNewPath();
                switch (entry.getChangeType()) {
                    case ADD -> d.type = 'A';
                    case DELETE -> d.type = 'D';
                    case RENAME -> d.type = 'R';
                    default -> d.type = 'M';
                }
                String patch = bytes.toString("UTF-8");
                if (patch.length() > 200_000) patch = patch.substring(0, 200_000) + "\n… (cut)";
                d.patch = patch;
                out.add(d);
            }
        }
        return out;
    }

    /**
     * Puts the files of {@code commitId} into the working tree (files that commit doesn't have are deleted): the
     * project can then be restored to that version and committed again.
     */
    public void restoreFiles(String commitId) throws Exception {
        try (Git git = open(); RevWalk walk = new RevWalk(git.getRepository())) {
            Repository repo = git.getRepository();
            RevCommit commit = walk.parseCommit(repo.resolve(commitId));
            Set<String> paths = new HashSet<>();
            try (TreeWalk tw = new TreeWalk(repo)) {
                tw.addTree(commit.getTree());
                tw.setRecursive(true);
                while (tw.next()) paths.add(tw.getPathString());
            }
            for (String p : GitProjectFiles.workTreeFiles(workTree).keySet()) {
                if (!paths.contains(p)) new File(workTree, p).delete();
            }
            git.checkout().setStartPoint(commit).setAllPaths(true).call();
        }
    }

    // ------------------------------------------------------------------ branches

    public List<String> localBranches() throws Exception {
        List<String> out = new ArrayList<>();
        try (Git git = open()) {
            for (Ref ref : git.branchList().call()) out.add(Repository.shortenRefName(ref.getName()));
        }
        return out;
    }

    /** Remote branches without a local branch of the same name ("origin/x" → "x"). */
    public List<String> remoteOnlyBranches() throws Exception {
        List<String> out = new ArrayList<>();
        try (Git git = open()) {
            Set<String> local = new HashSet<>();
            for (Ref ref : git.branchList().call()) local.add(Repository.shortenRefName(ref.getName()));
            for (Ref ref : git.branchList().setListMode(ListBranchCommand.ListMode.REMOTE).call()) {
                String name = Repository.shortenRefName(ref.getName());
                if (!name.startsWith("origin/") || name.equals("origin/HEAD")) continue;
                String b = name.substring("origin/".length());
                if (!local.contains(b)) out.add(b);
            }
        }
        return out;
    }

    public void createBranch(String name, boolean checkout) throws Exception {
        try (Git git = open()) {
            if (checkout) git.checkout().setCreateBranch(true).setName(name).call();
            else git.branchCreate().setName(name).call();
        }
    }

    /** Switches branches (a remote-only branch gets a local tracking branch). The working tree must be committed. */
    public void checkout(String name) throws Exception {
        try (Git git = open()) {
            boolean local = git.getRepository().findRef(Constants.R_HEADS + name) != null;
            CheckoutCommand checkout = git.checkout().setName(name);
            if (!local) {
                checkout.setCreateBranch(true).setStartPoint("origin/" + name)
                        .setUpstreamMode(CreateBranchCommand.SetupUpstreamMode.TRACK);
            }
            checkout.call();
        }
    }

    /** New branch starting at {@code commitId}, checked out. */
    public void createBranchAt(String name, String commitId) throws Exception {
        try (Git git = open()) {
            git.checkout().setCreateBranch(true).setName(name).setStartPoint(commitId).call();
        }
    }

    /** Back to the last commit: changed files are reset, new files deleted. */
    public void discardChanges() throws Exception {
        try (Git git = open()) {
            git.reset().setMode(ResetCommand.ResetType.HARD).setRef(Constants.HEAD).call();
            git.clean().setCleanDirectories(true).call();
        }
    }

    /** Valid branch name for Git. */
    public static boolean isValidBranchName(String name) {
        return name != null && !name.isEmpty() && Repository.isValidRefName(Constants.R_HEADS + name);
    }

    public void deleteBranch(String name) throws Exception {
        try (Git git = open()) {
            git.branchDelete().setBranchNames(name).setForce(true).call();
        }
    }

    public Outcome merge(String branch, String name, String email) throws Exception {
        try (Git git = open()) {
            ObjectId id = git.getRepository().resolve(branch);
            if (id == null) throw new IOException("Unknown branch " + branch);
            MergeResult result = git.merge().include(id).setCommit(true)
                    .setMessage("Merge branch '" + branch + "'").call();
            return outcome(result);
        }
    }

    private static Outcome outcome(MergeResult result) {
        Outcome o = new Outcome();
        if (result == null) {
            o.ok = true;
            return o;
        }
        MergeResult.MergeStatus status = result.getMergeStatus();
        o.message = status.toString();
        switch (status) {
            case ALREADY_UP_TO_DATE -> o.ok = true;
            case FAST_FORWARD, FAST_FORWARD_SQUASHED, MERGED, MERGED_SQUASHED, MERGED_NOT_COMMITTED -> {
                o.ok = true;
                o.changedFiles = true;
            }
            case CONFLICTING -> {
                o.changedFiles = true;
                if (result.getConflicts() != null) o.conflicts.addAll(new TreeSet<>(result.getConflicts().keySet()));
            }
            case FAILED -> {
                if (result.getFailingPaths() != null) {
                    o.message = "Local changes would be overwritten: " + String.join(", ", result.getFailingPaths().keySet());
                }
            }
            default -> {
            }
        }
        return o;
    }

    // ------------------------------------------------------------------ conflicts

    public void resolveWith(String path, boolean ours) throws Exception {
        try (Git git = open()) {
            git.checkout().setStage(ours ? CheckoutCommand.Stage.OURS : CheckoutCommand.Stage.THEIRS).addPath(path).call();
            git.add().addFilepattern(path).call();
        }
    }

    public void resolveWithText(String path, String text) throws Exception {
        Files.write(new File(workTree, path).toPath(), text.getBytes(StandardCharsets.UTF_8));
        try (Git git = open()) {
            git.add().addFilepattern(path).call();
        }
    }

    public void abortMerge() throws Exception {
        try (Git git = open()) {
            git.reset().setMode(ResetCommand.ResetType.HARD).setRef(Constants.HEAD).call();
            git.getRepository().writeMergeCommitMsg(null);
            git.getRepository().writeMergeHeads(null);
        }
    }

    public String mergeMessage() throws IOException {
        try (Git git = open()) {
            String msg = git.getRepository().readMergeCommitMsg();
            return msg == null || msg.trim().isEmpty() ? "Merge" : msg.trim();
        }
    }

    // ------------------------------------------------------------------ remote

    public String remoteUrl() throws IOException {
        try (Git git = open()) {
            return git.getRepository().getConfig().getString("remote", "origin", "url");
        }
    }

    public void setRemoteUrl(String url) throws IOException {
        try (Git git = open()) {
            StoredConfig config = git.getRepository().getConfig();
            if (url == null || url.trim().isEmpty()) {
                config.unsetSection("remote", "origin");
            } else {
                config.setString("remote", "origin", "url", url.trim());
                config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
            }
            config.save();
        }
    }

    public void fetch(CredentialsProvider credentials, ProgressMonitor monitor) throws Exception {
        try (Git git = open()) {
            git.fetch().setRemote("origin").setCredentialsProvider(credentials).setProgressMonitor(monitor)
                    .setRemoveDeletedRefs(true).call();
        }
    }

    /** Fetch + merge of origin/<current branch>. */
    public Outcome pull(CredentialsProvider credentials, ProgressMonitor monitor) throws Exception {
        try (Git git = open()) {
            Repository repo = git.getRepository();
            String branch = repo.getBranch();
            git.fetch().setRemote("origin").setCredentialsProvider(credentials).setProgressMonitor(monitor).call();
            if (repo.findRef(Constants.R_REMOTES + "origin/" + branch) == null) {
                Outcome o = new Outcome();
                o.ok = true;
                o.message = "NO_REMOTE_BRANCH";
                return o;
            }
            if (repo.resolve(Constants.HEAD) == null) {
                /* empty local repository: take the remote branch as it is */
                git.reset().setMode(ResetCommand.ResetType.HARD).setRef("origin/" + branch).call();
                setUpstream(repo, branch);
                Outcome o = new Outcome();
                o.ok = true;
                o.changedFiles = true;
                o.message = "FAST_FORWARD";
                return o;
            }
            PullResult result = git.pull().setRemote("origin").setRemoteBranchName(branch)
                    .setCredentialsProvider(credentials).setProgressMonitor(monitor).call();
            setUpstream(repo, branch);
            return outcome(result.getMergeResult());
        }
    }

    /** Pushes the current branch to origin and makes it the upstream. Returns a short result text. */
    public String push(CredentialsProvider credentials, ProgressMonitor monitor) throws Exception {
        try (Git git = open()) {
            Repository repo = git.getRepository();
            String branch = repo.getBranch();
            StringBuilder sb = new StringBuilder();
            boolean rejected = false;
            for (PushResult result : git.push().setRemote("origin").setCredentialsProvider(credentials)
                    .setProgressMonitor(monitor)
                    .setRefSpecs(new RefSpec(Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch)).call()) {
                for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                    RemoteRefUpdate.Status status = update.getStatus();
                    if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) rejected = true;
                    sb.append(status);
                    if (update.getMessage() != null) sb.append(": ").append(update.getMessage());
                }
            }
            if (rejected) throw new IOException("REJECTED " + sb);
            setUpstream(repo, branch);
            return sb.toString();
        }
    }

    private static void setUpstream(Repository repo, String branch) throws IOException {
        StoredConfig config = repo.getConfig();
        config.setString("branch", branch, "remote", "origin");
        config.setString("branch", branch, "merge", Constants.R_HEADS + branch);
        config.save();
    }

    public static void cloneInto(String url, File dir, CredentialsProvider credentials, ProgressMonitor monitor) throws Exception {
        try (Git git = Git.cloneRepository().setURI(url).setDirectory(dir).setCredentialsProvider(credentials)
                .setProgressMonitor(monitor).call()) {
            configureForAndroid(git.getRepository());
        }
    }

    /** Shared storage (FUSE) has no executable bits, symlinks or hard links. */
    static void configureForAndroid(Repository repo) throws IOException {
        StoredConfig config = repo.getConfig();
        config.setBoolean("core", null, "filemode", false);
        config.setBoolean("core", null, "symlinks", false);
        config.setBoolean("core", null, "supportsatomicfilecreation", false);
        config.setString("core", null, "autocrlf", "false");
        config.save();
    }
}
