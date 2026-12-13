// Tests for register-custom-form-properties.ts

import { afterEach, describe, expect, it } from "@jest/globals";

import { registerCustomFormProperties } from "../src/js/register-custom-form-properties.js";

import { resetTestState, TestState } from "./test-state.js";

afterEach(() => resetTestState());

describe("registerCustomFormProperties", () => {
  it("registers the code-library form properties", () => {
    TestState.customFormProperties = [];
    TestState.language = "en";
    registerCustomFormProperties();

    const byProperty = new Map(
      TestState.customFormProperties.map((entry) => [String(entry[0].property), entry[0]]),
    );

    // The CodBi enable checkbox has no `availableIf` guard and is therefore always the first row.
    expect(TestState.customFormProperties[0]?.[0].editor).toBe("CheckboxEditor");
    expect(TestState.customFormProperties[0]?.[0].cat).toBe("codbi-cat-main");
    expect(TestState.customFormProperties[0]?.[0].property).toBe("codbi-prop-enable");
    expect(TestState.customFormProperties[0]?.[0].label).toBe("CodBi enabled");

    // "Mark CodBi elements in the designer" slider switch (toggled globally with ALT+V).
    const markElements = byProperty.get("codbi-prop-mark-elements");
    expect(markElements?.editor).toBe(
      "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiSwitchEditor",
    );
    expect(markElements?.cat).toBe("codbi-cat-main");
    expect(markElements?.label).toBe("Marker");

    // "Preview mode": a preview switch appears on every element carrying `data-cb-func`.
    const preview = byProperty.get("codbi-prop-preview-elements");
    expect(preview?.editor).toBe(
      "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiSwitchEditor",
    );
    expect(preview?.label).toBe("Preview");

    const configTemplate = byProperty.get("codbi-prop-config-template");
    expect(configTemplate?.cat).toBe("codbi-cat-main");
    expect(configTemplate?.label).toBe("Config template");

    const standards = byProperty.get("codbi-prop-standards");
    expect(standards?.cat).toBe("codbi-cat-main");
    expect(standards?.label).toBe("Standard Configurations");

    // Repository sync section (Forgejo/Gitea pull).
    const gitRepoUrl = byProperty.get("codbi-prop-git-repo-url");
    expect(gitRepoUrl?.cat).toBe("codbi-cat-main");
    expect(gitRepoUrl?.editor).toBe(
      "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiGitSync",
    );
    expect(gitRepoUrl?.label).toBe("Repository URL");

    const gitBranch = byProperty.get("codbi-prop-git-branch");
    expect(gitBranch?.cat).toBe("codbi-cat-main");
    expect(gitBranch?.label).toBe("Branch");

    const gitToken = byProperty.get("codbi-prop-git-token");
    expect(gitToken?.cat).toBe("codbi-cat-main");
    expect(gitToken?.label).toBe("Access token");
  });
});
