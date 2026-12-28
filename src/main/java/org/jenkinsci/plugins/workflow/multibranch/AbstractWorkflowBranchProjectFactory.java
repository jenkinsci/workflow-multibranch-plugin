/*
 * The MIT License
 *
 * Copyright 2016 CloudBees, Inc.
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

import com.thoughtworks.xstream.XStreamException;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.BulkChange;
import hudson.model.Item;
import hudson.model.Items;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.branch.Branch;
import jenkins.branch.BranchProjectFactory;
import jenkins.branch.BranchProjectFactoryDescriptor;
import jenkins.branch.MultiBranchProject;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.SCMSourceCriteria;
import org.jenkinsci.plugins.workflow.flow.FlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;

/**
 * A selectable project factory for multibranch Pipelines.
 */
public abstract class AbstractWorkflowBranchProjectFactory extends BranchProjectFactory<WorkflowJob,WorkflowRun> {

    private static final Logger LOGGER = Logger.getLogger(AbstractWorkflowBranchProjectFactory.class.getName());

    protected abstract FlowDefinition createDefinition();

    protected abstract SCMSourceCriteria getSCMSourceCriteria(SCMSource source);

    @Override public WorkflowJob newInstance(Branch branch) {
        WorkflowJob job = new WorkflowJob(getOwner(), branch.getEncodedName());
        setBranch(job, branch);
        return job;
    }

    @NonNull
    @Override public Branch getBranch(@NonNull WorkflowJob project) {
        return project.getProperty(BranchJobProperty.class).getBranch();
    }

    @NonNull
    @Override public WorkflowJob setBranch(@NonNull WorkflowJob project, @NonNull Branch branch) {
        try (BulkChange bc = new BulkChange(project)) {
            FlowDefinition newDefinition = createDefinition();
            boolean definitionChanged = !objectsOrXmlEqual(project.getDefinition(), newDefinition);
            if (definitionChanged) {
                project.setDefinition(newDefinition);
            }
            BranchJobProperty property = project.getProperty(BranchJobProperty.class);
            if (property == null) {
                project.addProperty(new BranchJobProperty(branch));
                bc.commit();
            } else if (definitionChanged || !branchesEqual(property.getBranch(), branch)) {
                property.setBranch(branch);
                bc.commit();
            } else {
                property.setBranch(branch);
            }
        } catch (IOException x) {
            LOGGER.log(Level.WARNING, null, x);
        }
        return project;
    }

    private static boolean branchesEqual(@NonNull Branch a, @NonNull Branch b) {
        if (a == b) {
            return true;
        }
        if (a.getClass() != b.getClass() || !a.equals(b)) {
            return false;
        }
        SCMHead aHead = a.getHead();
        SCMHead bHead = b.getHead();
        if (aHead.getClass() != SCMHead.class && !objectsOrXmlEqual(aHead, bHead)) {
            return false;
        }
        return collectionsOrXmlEqual(a.getActions(), b.getActions())
                && collectionsOrXmlEqual(a.getProperties(), b.getProperties())
                && objectsOrXmlEqual(a.getScm(), b.getScm());
    }

    private static boolean collectionsOrXmlEqual(@NonNull List<?> a, @NonNull List<?> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return true;
        }
        if (a.size() != b.size()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        return xmlEquals(a, b);
    }

    private static boolean objectsOrXmlEqual(Object a, Object b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (a == null || b == null || a.getClass() != b.getClass()) {
            return false;
        }
        return xmlEquals(a, b);
    }

    private static boolean xmlEquals(@NonNull Object a, @NonNull Object b) {
        try {
            return Items.XSTREAM2.toXML(a).equals(Items.XSTREAM2.toXML(b));
        } catch (XStreamException e) {
            LOGGER.log(Level.FINE, "Could not serialize objects to compare for equality", e);
            return false;
        }
    }

    @Override public boolean isProject(Item item) {
        return item instanceof WorkflowJob && ((WorkflowJob) item).getProperty(BranchJobProperty.class) != null;
    }

    protected static abstract class AbstractWorkflowBranchProjectFactoryDescriptor extends BranchProjectFactoryDescriptor {

        @SuppressWarnings("rawtypes")
        @Override public boolean isApplicable(Class<? extends MultiBranchProject> clazz) {
            return WorkflowMultiBranchProject.class.isAssignableFrom(clazz);
        }

    }

}
