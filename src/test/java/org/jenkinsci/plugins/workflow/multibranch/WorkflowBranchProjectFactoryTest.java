/*
 * The MIT License
 *
 * Copyright 2015 CloudBees, Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

package org.jenkinsci.plugins.workflow.multibranch;

import hudson.XmlFile;
import hudson.model.Saveable;
import hudson.model.listeners.SaveableListener;
import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import jenkins.branch.BranchProperty;
import jenkins.branch.BranchSource;
import jenkins.branch.NamedExceptionsBranchPropertyStrategy;
import jenkins.branch.NoTriggerBranchProperty;
import jenkins.plugins.git.GitSCMSource;
import jenkins.plugins.git.GitSampleRepoRule;
import jenkins.plugins.git.traits.BranchDiscoveryTrait;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import static org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProjectTest.scheduleAndFindBranchProject;
import org.junit.Test;
import static org.junit.Assert.*;
import org.junit.ClassRule;
import org.junit.Rule;
import org.jvnet.hudson.test.BuildWatcher;
import org.jvnet.hudson.test.Issue;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.JenkinsSessionRule;
import org.jvnet.hudson.test.TestExtension;

public class WorkflowBranchProjectFactoryTest {

    @ClassRule public static BuildWatcher buildWatcher = new BuildWatcher();
    @Rule public JenkinsSessionRule story = new JenkinsSessionRule();
    @Rule public GitSampleRepoRule sampleRepo = new GitSampleRepoRule();

    @Issue("JENKINS-30744")
    @Test public void slashyBranches() throws Throwable {
        story.then(j -> {
                sampleRepo.init();
                sampleRepo.git("checkout", "-b", "dev/main");
                String script =
                    "echo \"branch=${env.BRANCH_NAME}\"\n" +
                    "node {\n" +
                    "  checkout scm\n" +
                    "  echo \"workspace=${pwd().replaceFirst('.+dev', 'dev')}\"\n" +
                    "}";
                sampleRepo.write("Jenkinsfile", script);
                sampleRepo.git("add", "Jenkinsfile");
                sampleRepo.git("commit", "--all", "--message=flow");
                WorkflowMultiBranchProject mp = j.jenkins.createProject(WorkflowMultiBranchProject.class, "p");
                GitSCMSource source = new GitSCMSource(sampleRepo.toString());
                source.setTraits(Collections.singletonList(new BranchDiscoveryTrait()));
                mp.getSourcesList().add(new BranchSource(source));
                WorkflowJob p = scheduleAndFindBranchProject(mp, "dev%2Fmain");
                assertEquals(1, mp.getItems().size());
                j.waitUntilNoActivity();
                WorkflowRun b1 = p.getLastBuild();
                assertEquals(1, b1.getNumber());
                j.assertLogContains("branch=dev/main", b1);
                j.assertLogContains("workspace=dev_main", b1);
                verifyProject(j, p);
                sampleRepo.write("Jenkinsfile", script.replace("branch=", "Branch="));
        });
        story.then(j -> {
                WorkflowJob p = j.jenkins.getItemByFullName("p/dev%2Fmain", WorkflowJob.class);
                assertNotNull(p);
                sampleRepo.git("commit", "--all", "--message=Flow");
                sampleRepo.notifyCommit(j);
                WorkflowRun b2 = p.getLastBuild();
                assertEquals(2, b2.getNumber());
                j.assertLogContains("Branch=dev/main", b2);
                j.assertLogContains("workspace=dev_main", b2);
                verifyProject(j, p);
        });
    }
    private static void verifyProject(JenkinsRule j, WorkflowJob p) throws Exception {
        assertEquals("dev%2Fmain", p.getName());
        assertEquals("dev/main", p.getDisplayName());
        assertEquals("p/dev%2Fmain", p.getFullName());
        assertEquals("p » dev/main", p.getFullDisplayName());
        j.createWebClient().getPage(p);
        assertEquals(new File(new File(p.getParent().getRootDir(), "branches"), "dev-main.k31kdj"), p.getRootDir());
    }

    @Test public void avoidUnconditionalSaveOnUnchangedBranchScan() throws Throwable {
        RecordingSaveListener.clear();
        story.then(j -> {
            sampleRepo.init();
            sampleRepo.write("Jenkinsfile", "echo 'hi'");
            sampleRepo.git("add", "Jenkinsfile");
            sampleRepo.git("commit", "--all", "--message=init");
            sampleRepo.git("checkout", "-b", "release");

            WorkflowMultiBranchProject mp = j.jenkins.createProject(WorkflowMultiBranchProject.class, "p");
            GitSCMSource source = new GitSCMSource("source-id", sampleRepo.toString(), "", "*", "", false);
            BranchSource branchSource = new BranchSource(source);
            branchSource.setStrategy(new NamedExceptionsBranchPropertyStrategy(
                    new BranchProperty[0],
                    new NamedExceptionsBranchPropertyStrategy.Named[] {
                        new NamedExceptionsBranchPropertyStrategy.Named(
                                "release", new BranchProperty[] {new NoTriggerBranchProperty()})
                    }));
            mp.getSourcesList().add(branchSource);

            WorkflowJob master = scheduleAndFindBranchProject(mp, "master");
            WorkflowJob release = scheduleAndFindBranchProject(mp, "release");
            j.waitUntilNoActivity();
            assertEquals(2, master.getNextBuildNumber());
            assertEquals(1, release.getNextBuildNumber());

            // Direct setBranch with unchanged Branch and definition must not trigger any save.
            RecordingSaveListener.clear();
            AbstractWorkflowBranchProjectFactory factory =
                    (AbstractWorkflowBranchProjectFactory) mp.getProjectFactory();
            BranchJobProperty masterProp = master.getProperty(BranchJobProperty.class);
            assertNotNull(masterProp);
            factory.setBranch(master, masterProp.getBranch());
            assertEquals(Collections.emptyList(), RecordingSaveListener.savedJobs);

            // Unchanged rescan must not save existing branch jobs from setBranch.
            RecordingSaveListener.clear();
            mp.scheduleBuild2(0).getFuture().get();
            j.waitUntilNoActivity();
            WorkflowMultiBranchProjectTest.showIndexing(mp);
            assertEquals(Collections.emptyList(), RecordingSaveListener.factorySavedJobs);

            // Updating a BranchProperty must detect the change and save both affected jobs.
            GitSCMSource updatedSource = new GitSCMSource("source-id", sampleRepo.toString(), "", "*", "", false);
            BranchSource updatedBranchSource = new BranchSource(updatedSource);
            updatedBranchSource.setStrategy(new NamedExceptionsBranchPropertyStrategy(
                    new BranchProperty[0],
                    new NamedExceptionsBranchPropertyStrategy.Named[] {
                        new NamedExceptionsBranchPropertyStrategy.Named(
                                "master", new BranchProperty[] {new NoTriggerBranchProperty()})
                    }));
            mp.getSourcesList().clear();
            mp.getSourcesList().add(updatedBranchSource);

            RecordingSaveListener.clear();
            mp.scheduleBuild2(0).getFuture().get();
            j.waitUntilNoActivity();
            WorkflowMultiBranchProjectTest.showIndexing(mp);
            assertTrue("master should be saved when BranchProperty changes",
                    RecordingSaveListener.factorySavedJobs.contains("master"));
            assertTrue("release should be saved when BranchProperty is removed",
                    RecordingSaveListener.factorySavedJobs.contains("release"));

            // Changing scriptPath on the factory must also persist through setBranch.
            RecordingSaveListener.clear();
            ((WorkflowBranchProjectFactory) factory).setScriptPath("Jenkinsfile.custom");
            BranchJobProperty updatedMasterProp = master.getProperty(BranchJobProperty.class);
            assertNotNull(updatedMasterProp);
            factory.setBranch(master, updatedMasterProp.getBranch());
            assertTrue("master should be saved when scriptPath changes",
                    RecordingSaveListener.factorySavedJobs.contains("master"));
        });
        story.then(j -> {
            WorkflowJob master = j.jenkins.getItemByFullName("p/master", WorkflowJob.class);
            assertNotNull(master);
            BranchJobProperty prop = master.getProperty(BranchJobProperty.class);
            assertNotNull(prop);
            assertTrue("NoTriggerBranchProperty change should survive reload",
                    prop.getBranch().hasProperty(NoTriggerBranchProperty.class));
            assertEquals(new SCMBinder("Jenkinsfile.custom"), master.getDefinition());
        });
    }

    @TestExtension("avoidUnconditionalSaveOnUnchangedBranchScan")
    public static class RecordingSaveListener extends SaveableListener {
        static final List<String> savedJobs = new CopyOnWriteArrayList<>();
        static final List<String> factorySavedJobs = new CopyOnWriteArrayList<>();

        static void clear() {
            savedJobs.clear();
            factorySavedJobs.clear();
        }

        @Override public void onChange(Saveable o, XmlFile file) {
            if (o instanceof WorkflowJob) {
                String name = ((WorkflowJob) o).getName();
                savedJobs.add(name);
                for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                    if (AbstractWorkflowBranchProjectFactory.class.getName().equals(frame.getClassName())
                            && "setBranch".equals(frame.getMethodName())) {
                        factorySavedJobs.add(name);
                        break;
                    }
                }
            }
        }
    }

}
