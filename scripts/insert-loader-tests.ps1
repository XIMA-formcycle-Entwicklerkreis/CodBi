$spec = 'src/main/web/packages/form/__tests__/global-scope-deep.spec.ts'
$enc = New-Object System.Text.UTF8Encoding($false)

$l = New-Object System.Collections.Generic.List[string]
foreach ($ln in [System.IO.File]::ReadAllLines((Resolve-Path $spec))) { $l.Add($ln) }

# 1) Add `jest` to the @jest/globals import (line 1, index 0).
$l[0] = 'import { describe, expect, it, beforeEach, afterEach, jest } from "@jest/globals";'

# 2) Guards to prevent corrupting the file if indices drifted.
if ($l[595] -notlike '*describe("disables loading animation per priority"*') { throw "Unexpected start index" }
if ($l[656] -ne '  });') { throw "Unexpected end index" }

# 3) Remove the previously-inserted block (0-based 595..656).
$l.RemoveRange(595, 62)

# 4) Insert the corrected spy-based block at index 595.
$block = @'
  describe("disables loading animation per priority", () => {
    const registeredWrapper = (name: string, func: string): HTMLElement => {
      const wrapper = document.createElement("div");
      const el = document.createElement("div");
      el.setAttribute("data-cb-func", func);
      el.setAttribute("data-name", name);
      wrapper.appendChild(el);
      document.body.appendChild(wrapper);
      return wrapper;
    };

    afterEach(() => {
      delete (window as any).codbiSettings;
      document.body.innerHTML = "";
    });

    it("injects loader when no disable setting is active", async () => {
      const spy = jest.spyOn(codbi, "injectLoadingAnim" as any);
      codbi.registerFunctionality("ld.default", () => {});
      registeredWrapper("ld-default", "ld.default");
      await codbi.checkAttributes();
      expect(spy).toHaveBeenCalled();
    });

    it("skips loader globally when the plugin property disables it", async () => {
      (window as any).codbiSettings = { disableLoader: true };
      const spy = jest.spyOn(codbi, "injectLoadingAnim" as any);
      codbi.registerFunctionality("ld.global", () => {});
      registeredWrapper("ld-global", "ld.global");
      await codbi.checkAttributes();
      expect(spy).not.toHaveBeenCalled();
    });

    it("skips loader for all elements when the form CodBi panel switch is on", async () => {
      (window as any).codbiSettings = { disableFormLoader: true };
      const spy = jest.spyOn(codbi, "injectLoadingAnim" as any);
      codbi.registerFunctionality("ld.form", () => {});
      registeredWrapper("ld-form", "ld.form");
      await codbi.checkAttributes();
      expect(spy).not.toHaveBeenCalled();
    });

    it("skips loader for one element via data-cb-LOADER=none (element-level switch)", async () => {
      const spy = jest.spyOn(codbi, "injectLoadingAnim" as any);
      codbi.registerFunctionality("ld.element", () => {});
      const el = document.createElement("div");
      el.setAttribute("data-cb-func", "ld.element");
      el.setAttribute("data-cb-LOADER", "none");
      el.setAttribute("data-name", "ld-element");
      document.body.appendChild(el);
      await codbi.checkAttributes();
      expect(spy).not.toHaveBeenCalled();
    });

    it("skips loader when element, form and global disable settings are all active", async () => {
      (window as any).codbiSettings = { disableLoader: true, disableFormLoader: true };
      const spy = jest.spyOn(codbi, "injectLoadingAnim" as any);
      codbi.registerFunctionality("ld.all", () => {});
      const el = document.createElement("div");
      el.setAttribute("data-cb-func", "ld.all");
      el.setAttribute("data-cb-LOADER", "none");
      el.setAttribute("data-name", "ld-all");
      document.body.appendChild(el);
      await codbi.checkAttributes();
      expect(spy).not.toHaveBeenCalled();
    });
  });
'@

$blockLines = $block -split "`r?`n"
while ($blockLines.Count -gt 0 -and $blockLines[$blockLines.Count - 1] -eq '') { $blockLines.RemoveAt($blockLines.Count - 1) }
for ($i = 0; $i -lt $blockLines.Count; $i++) { $l.Insert(595 + $i, $blockLines[$i]) }

[System.IO.File]::WriteAllLines((Resolve-Path $spec), $l, $enc)
Write-Output 'DONE'