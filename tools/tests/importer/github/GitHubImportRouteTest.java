package pro.sketchware.activities.github;
import java.io.File;
/** Calls the real archive inspector, not a duplicate of its routing rules. No GitHub account/network needed. */
public final class GitHubImportRouteTest {
 public static void check(File archive)throws Exception {
  var contents=GitHubProjectImport.inspect(archive);
  if(!contents.androidProject || !contents.backups.isEmpty())throw new AssertionError("GitHub archive not routed to project conversion");
 }
}
