// #region Imports
// #region Types
// #region Angular
import type { AfterViewInit } from "@angular/core";
import type { Observable } from "rxjs";
// #endregion Angular
// #region PrimeNG
import type { TreeFilterEvent, TreeNodeSelectEvent } from "primeng/tree";
import type { TreeNode } from "primeng/api";
// #endregion PrimeNG
// #region Transloco
import type { Translation, TranslocoLoader } from "@ngneat/transloco";
// #endregion Transloco
import type { TMessageKey } from "codbi-common";
// #endregion Types
// #region XIMA
import { getJQuery } from "@de-xima/fc-form-designer";
import { i18n } from "../../../../../../../../src/js/i18n";
// #endregion XIMA
// #region Angular
// biome-ignore lint/style/useImportType: Need ChangeDetectorRef as an injection token.
import { ChangeDetectorRef, Component, ViewEncapsulation, Input, ViewChild, ElementRef } from "@angular/core";
// biome-ignore lint/style/useImportType: Need HttpClient as an injection token.
import { HttpClient } from "@angular/common/http";
import { BrowserAnimationsModule } from "@angular/platform-browser/animations";
import { BrowserModule } from "@angular/platform-browser";
import { CommonModule } from "@angular/common";
import { Injectable } from "@angular/core";
// #endregion Angular
// #region PrimeNG
import { type Tree, TreeModule } from "primeng/tree";
import { TabsModule } from "primeng/tabs";
import { type Splitter, SplitterModule } from "primeng/splitter";
import { AccordionModule } from "primeng/accordion";
import { TagModule } from "primeng/tag";
import { FormsModule } from "@angular/forms";
import { TableModule } from "primeng/table";
// #endregion PrimeNG
// #region TinyMCE
import { EditorModule, TINYMCE_SCRIPT_SRC } from "@tinymce/tinymce-angular";
// #endregion TinyMCE
// #region Transloco
// biome-ignore lint/style/useImportType: Need TranslocoService as an injection token.
import { TranslocoService } from "@ngneat/transloco";
import { TranslocoPipe, TranslocoModule } from "@ngneat/transloco";
// #endregion Transloco
// #region ZOD
import { json, parse, set, z } from "zod";
// #endregion ZOD
// #region XDBC
import { DEFINED } from "xdbc/src/DBC/DEFINED";
import { TYPE } from "xdbc/src/DBC/TYPE";
import { INSTANCE } from "xdbc/src/DBC/INSTANCE";
import { REGEX } from "xdbc/src/DBC/REGEX";
// #endregion XDBC
// #endregion Imports
// #region Interfaces
/** Defines a contract for {@link object }s representing API-Doc Parameter. */
interface ApiParameter {
  /** The parameter's name. */
  Name: string;
  /** The parameter description. */
  Description: string;
  /** The parameter's id. */
  id: number;
  /** An optional detailed prompt describing how the AI should implement this parameter/global/class. */
  Prompt?: string;
  /** For **E**lement-**P**laceholder parameters: the datatype hint (e.g. "array", "string", "enum"). */
  Type?: string;
  /**
   * The known values of an option/enum parameter, entered as a comma-separated list (e.g.
   * "Central, Unity, Outskirts"). Persisted as the signature parameter's `options` array.
   */
  Options?: string;
  /** For **E**lement-**P**laceholder parameters: whether the parameter may be omitted. */
  Optional?: boolean;
  /** For **E**lement-**P**laceholder parameters: whether further trailing parameters may follow. */
  Variadic?: boolean;
}
/** One persisted **E**lement-**P**laceholder parameter signature entry. */
interface ApiSignatureParam {
  /** The 1-based parameter index. */
  index?: number;
  /** An optional human readable name. */
  name?: string;
  /** The datatype hint. */
  type?: string;
  /** Whether the parameter may be omitted. */
  optional?: boolean;
  /** Whether further trailing parameters may follow. */
  variadic?: boolean;
  /** Known valid values of an option/enum parameter. */
  options?: Array<string>;
  /** A short description. */
  description?: string;
}
/** A persisted **E**lement-**P**laceholder signature stored alongside an EP's local documentation. */
interface ApiSignature {
  /** The ordered parameters. */
  params?: Array<ApiSignatureParam>;
  /** The result datatype hint. */
  returnType?: string;
  /** The origin of the signature (e.g. "manager", "tsdoc"). */
  source?: string;
}
/** Defines a contract for an imported, or from the CodBi-Resourceservlet loaded, local API-Documentation. */
interface ImportedApiDoc {
  /** The details to CodBi Standard Configurations. */
  detStandards: {
    [key: string]: {
      /** The standard's description. */
      Description: string;
      /** The global variables defined by the standard. */
      globals: ApiParameter[];
      /** The CSS-Classes parameters defined by the standard. */
      classes: ApiParameter[];
    };
  };
  /** The details to CodBi Functionalities. */
  detFunctionalities: { [key: string]: { Description: string; Parameter: ApiParameter[] } };
  /** The details to CodBi Elementplaceholder. */
  detElementplaceholder: { [key: string]: { Description: string; Parameter: ApiParameter[] } };
  /** Stores incoming API-Doc-Data in a way that is more appropriate for JSON.*/
  docsAPI: [{ [key: string]: string }];
  /** The files containing the actual code for CodBi Standard-Configurations. */
  fileListing: Array<string>;
  /** The files containing the actual code for CodBi Elementplaceholder. */
  fslElementplaceholder: Array<string>;
  /** The files containing the actual code for CodBi Functionalities. */
  fslFunctionalities: Array<string>;
}
/**
 * Defines a contract for {@link object }s representing a {@link TreeNode.data } suitable for the representation
 * of a local API-Doc entry. */
interface TreeNodeData {
  /** The {@link TreeNode.label } duplicated for internal processment. */
  label: string;
  /** The Description of either the represented functionality, elementplaceholder or standard configuration. */
  Description: string;
  /** The CSS-Classes defined, if we're dealing with a CodBi Standard Configuration. */
  classes: ApiParameter[];
  /** The global Variables defined, if we're dealing with a CodBi Standard Configuration. */
  globals: ApiParameter[];
  /** The parameter defined, if we're dealing with either a CodBi Functionality or an Elementplaceholder. */
  Parameter: ApiParameter[];
  /** The optional internal Notes. */
  Notes: string;
  /** Whether this node was imported during the current session. */
  Imported?: boolean;
  /** The element's condensed prompt (transmitted to the AI as a compact/condensed prompt). */
  CondensedPrompt?: string;
  /** The element's detailed prompt (transmitted to the AI as part of the detailed prompt). */
  DetailedPrompt?: string;
  /**
   * The FORMCYCLE widget class names a **Functionality** may be applied to (comma/space separated,
   * e.g. `XFieldSet, XContainer`). Empty/absent ⇒ "any element". Only meaningful for functionalities.
   *
   * Persisted under the canonical **`supportedFormelementtypes`** key — the SAME key the built-in
   * functionality `.json` files carry and the designer reads to decide which element types a
   * functionality may be applied to. (An earlier revision wrote it as `formElements`, which nothing
   * on the designer side reads, so a selection made here had no effect in the config panel.)
   */
  supportedFormelementtypes?: string | string[];
  /** LEGACY alias written by an older sync; read as a fallback and migrated on the next save. */
  formElements?: string;
  /**
   * The short (one-sentence) description of the element, per designer language (e.g. `{ en, de, it }`).
   * Only meaningful for functionalities: it is shown as the tooltip of the functionality's parameter
   * group header in the config panel. A plain string is treated as the English/base value. */
  Summary?: string | I18nSummary;
  /** The detailed prompts of the element's parameters (name → prompt). */
  ParameterPrompts?: { [key: string]: string };
  /** The detailed prompts of the element's global variables (name → prompt). */
  GlobalPrompts?: { [key: string]: string };
  /** The detailed prompts of the element's CSS classes (name → prompt). */
  ClassPrompts?: { [key: string]: string };
}
/** Defines a contract for elements of the {@link APIDocJSON }s. */
interface InputDataItem {
  /** The Description of either the represented functionality, elementplaceholder or standard configuration. */
  Description?: string;
  /** The global Variables defined, if we're dealing with a CodBi Standard Configuration. */
  globals?: { [name: string]: string } | SimplifiedNamedItem[];
  /**
   * The CSS-Classes defined, if we're dealing with a CodBi Standard Configuration. Each value is
   * either the legacy/manager plain-string description or — under the optimised shape emitted by the
   * build-time generator — an object holding the description together with its FORMCYCLE widget list. */
  classes?: { [name: string]: { description?: string; formelementtypes?: string[] } | string } | SimplifiedNamedItem[];
  /** The parameter defined, if we're dealing with either a CodBi Functionality or an Elementplaceholder. */
  Parameter?: { [name: string]: string } | SimplifiedNamedItem[];
  /**
   * The FORMCYCLE widget class names a **Functionality** may be applied to (either a CSV string or an
   * array). Empty/absent ⇒ "any element". */
  supportedFormelementtypes?: string | string[];
  /** LEGACY alias of {@link InputDataItem.supportedFormelementtypes} (written by an older sync). */
  formElements?: string | string[];
  /** The short (one-sentence) description of the element (a plain string or a per-language map). */
  Summary?: string | I18nSummary;
  /** Stores the JS-Code for that CodBi-Element. */
  Code: string | undefined;
  /** The element's condensed prompt (transmitted to the AI as a compact/condensed prompt). */
  CondensedPrompt?: string;
  /** The element's detailed prompt (transmitted to the AI as part of the detailed prompt). */
  DetailedPrompt?: string;
  /** The detailed prompts of the element's parameters (name → prompt). */
  ParameterPrompts?: { [key: string]: string };
  /** The detailed prompts of the element's global variables (name → prompt). */
  GlobalPrompts?: { [key: string]: string };
  /** The detailed prompts of the element's CSS classes (name → prompt). */
  ClassPrompts?: { [key: string]: string };
  /** The typed signature of an **E**lement-**P**laceholder's parameters (index → datatype). */
  Signature?: ApiSignature;
}
/**
 * A short-description map keyed by designer language (e.g. `{ en, de, it }`). The known languages are
 * declared explicitly so dot access remains valid under `noPropertyAccessFromIndexSignature`.
 */
interface I18nSummary {
  en?: string;
  de?: string;
  it?: string;
  [lang: string]: string | undefined;
}
/** Defines a contract for {@link object }s that represent local API Documentation to be merged to already existing one. */
interface APIDocJSON {
  /** The CodBi Standard-Configurations defined. */
  detStandards?: { [key: string]: InputDataItem };
  /** The CodBi Functionalities defined. */
  detFunctionalities?: { [key: string]: InputDataItem };
  /** The CodBi Elementplaceholder defined. */
  detElementplaceholder?: { [key: string]: InputDataItem };
  /** Stores incoming API-Doc-Data in a way that is more appropriate for JSON.*/
  docsAPI?: string[];
  /** The files containing the actual code for CodBi Standard-Configurations. */
  fileListing?: string;
  /** The files containing the actual code for CodBi Elementplaceholder. */
  fslElementplaceholder?: string;
  /** The files containing the actual code for CodBi Functionalities. */
  fslFunctionalities?: string;
}
/** Defines a contract for local API-Docs that may be merged with others. */
interface APIDoc_MergeableTreeNode {
  /** The defined CodBi Standard Configurations's details. */
  detStandards?: TreeNode[];
  /** The defined CodBi Standard Functionality's details. */
  detFunctionalities?: TreeNode[];
  /** The defined CodBi Standard Element Placeholder's details. */
  detElementplaceholder?: TreeNode[];
  /** Stores incoming API-Doc-Data in a way that is more appropriate for JSON.*/
  docsAPI?: TreeNode[];
  /** The files containing the actual code for CodBi Standard-Configurations. */
  fileListing?: string[];
  /** The files containing the actual code for CodBi Elementplaceholder. */
  fslElementplaceholder?: string[];
  /** The files containing the actual CodBi Functionalitie's code. */
  fslFunctionalities?: string[];
  /** Further top-level {@link TreeNode }s. */
  [key: string]: TreeNode[] | string[] | undefined;
}
/** A contract for {@link object }s describing a CodBi-Functionality, -Elementplaceholder or -Standard Configuration.*/
interface SimplifiedNamedItem {
  /** The CodBi-Element's name. */
  Name?: string;
  /** The CodBi-Element's description. */
  Description?: string;
  /** The CodBi-Element's further properties. */
  [key: string]: unknown;
}
// #endregion Interfaces
// #region Classes
// #region Transloco
@Injectable({
  providedIn: "root",
})
/** The {@link TranslocoLoader } acquiring the translations via the CodBi-Resourceservlet. */
export class TranslocoHttpLoader implements TranslocoLoader {
  /** Stores the reference to the injected {@link HttpClient }. */
  protected httpClient: HttpClient | undefined;
  /**
   * Creates this {@link TranslocoHttpLoader } by sett the {@link TranslocoHttpLoader.httpClient } to use.
   *
   * @param httpClient The {@link HttpClient } provided by Angular. */
  constructor(httpClient: HttpClient) {
    this.httpClient = httpClient;
  }
  /**
   * Fetches the translation file for a given language and optional scope.
   *
   * @param lang  The language {@link string }-code (e.g., 'en', 'es').
   *
   * @returns An {@link Observable } that emits the {@link Translation }-JSON. */
  getTranslation(lang: string): Observable<Translation> {
    return this.httpClient.get<Translation>(
      `${window.location.href.split("/").slice(0, 4).join("/")}/plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/i18n/LocalAPIDocManager/${lang}.json`,
    );
  }
}
// #endregion Transloco
// #region Helper
/** An actual {@link ApiParameter }-Implementation. */
class CommonApiParameter implements ApiParameter {
  /** See {@link ApiParameter.Name }. */
  Name: string = "";
  /** See {@link ApiParameter.Description }. */
  Description: string = "";
  /** See {@link ApiParameter.id }. */
  id: number;
  /** See {@link ApiParameter.Prompt }. */
  Prompt: string = "";
  /** See {@link ApiParameter.Type }. */
  Type: string = "";
  /** See {@link ApiParameter.Optional }. */
  Optional: boolean = false;
  /** See {@link ApiParameter.Variadic }. */
  Variadic: boolean = false;
  /**
   * Creates this {@link ApiParameter } by setting it's {@link ApiParameter.Name },
   * {@link ApiParameter.Description } and a {@link Math.random } id.
   *
   * @param name        The {@link ApiParameter.Name }.
   * @param description The {@link ApiParameter.Description }.
   * @param prompt      The optional {@link ApiParameter.Prompt }.
   * @param id          The optional {@link ApiParameter.id } that will be generate {@link Math.random }ly,
   *                    if omitted.
   * @param type        The optional {@link ApiParameter.Type } (Element-Placeholder datatype hint).
   * @param optional    The optional {@link ApiParameter.Optional } flag.
   * @param variadic    The optional {@link ApiParameter.Variadic } flag. */
  constructor(
    name: string,
    description: string,
    prompt: string = "",
    id: number = Math.random(),
    type: string = "",
    optional: boolean = false,
    variadic: boolean = false,
  ) {
    this.Name = name;
    this.Description = description;
    this.Prompt = prompt;
    this.id = id;
    this.Type = type;
    this.Optional = optional;
    this.Variadic = variadic;
  }
}
// #endregion Helper
/**
 * A dialogue providing the means to manage persistent local CodBi API documentation.
 * Overall export/import is available for backup.
 * Specific export/import is available in order to facilitate sharing of code.
 * Promoting CodBi-GitHub for contribution. */
@Component({
  selector: "cb-manager",
  imports: [
    CommonModule,
    TranslocoPipe,
    TranslocoModule,
    TabsModule,
    TreeModule,
    SplitterModule,
    AccordionModule,
    EditorModule,
    BrowserAnimationsModule,
    BrowserModule,
    TagModule,
    FormsModule,
    TableModule,
  ],
  providers: [
    {
      provide: TINYMCE_SCRIPT_SRC,
      useValue: `${window.location.href.split("/").slice(0, 4).join("/")}/plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce/tinymce.min.js`,
    },
  ],
  templateUrl: "./manager.html",
  styleUrl: "./manager.scss",
  encapsulation: ViewEncapsulation.None,
})
export class Manager implements AfterViewInit {
  // #region Layout
  /** The {@link Splitter } constituting the two main areas of this {@link Manager }. */
  @ViewChild("Splitter") Splitter!: Splitter;
  /**
   * Handles the Resizing of the {@link Manage.Splitter } by storing it's {@link Splitter.panelSizes } into the
   * {@link localStorage } in order to restore it when this {@link Manager } gets constructed.
   *
   * @param event As provided by Angular. */
  protected onMainPanelResize() {
    localStorage.setItem("CodBi_LocalAPIDocManager_Splitter_PanelSizes", JSON.stringify(this.Splitter.panelSizes));
  }
  // #endregion Layout
  // #region Component References
  @ViewChild("CodBi_LocalAPIDoc", { read: ElementRef }) CodBi_LocalAPIDoc!: ElementRef;
  // #endregion Component References
  // #region Node Management
  /**
   * Sets {@link Manager.filtering } accordingly.
   *
   * @param event As provided by Angular. */
  protected onFilterNodes(event: TreeFilterEvent) {
    this.filtering = event.filter !== "";
  }
  /**
   * Sets the expanded state of the {@link TreeNode } to start at up to the topmost one to the value **toSet**.
   *
   * @param toSet The state to set on the {@link TreeNode }s.
   * @param start The {@link TreeNode } where to start setting at. */
  protected setStateToTopmost(toSet: boolean, start: TreeNode) {
    do {
      start.expanded = toSet;
      // biome-ignore lint/style/noParameterAssign: N/A
      start = start.parent;
    } while (start !== undefined);
  }
  /** States whether the {@link Manager.CodBi_LocalAPIDoc_Tree } is currently filtering or not. */
  protected filtering: boolean = false;
  /**
   * Retrieves all children of the {@link TreeNode } specified.
   *
   * @param from The {@link TreeNode } tmo retrieve the children from.
   *
   * @returns The requested {@link Array < TreeNode >}. */
  protected retrieveChildnodes(from: TreeNode): Array<TreeNode> {
    const result = new Array<TreeNode>();

    for (const child of from.children) {
      result.push(child);

      for (const furtherChild of this.retrieveChildnodes(child)) {
        result.push(furtherChild);
      }
    }

    return result;
  }
  // #region New Node Dialog
  @ViewChild("CodBi_LocalAPIDoc_New_Panel_Add") CodBi_LocalAPIDoc_New_Panel_Add!: ElementRef;
  @ViewChild("CodBi_LocalAPIDoc_New") CodBi_LocalAPIDoc_New!: ElementRef;
  @ViewChild("CodBi_LocalAPIDoc_Add") CodBi_LocalAPIDoc_Add!: ElementRef;
  @ViewChild("CodBi_LocalAPIDoc_New_Name") CodBi_LocalAPIDoc_New_Name!: ElementRef;
  // #region Create New Element
  /**
   * The {@link HTMLParagraphElement } stating that the local CodBi-Element to created with the specified
   * {@link Manager.CodBi_LocalAPIDoc_New_Name } is already taken by a native CodBi-Element. */
  @ViewChild("CodBi_LocalAPIDoc_New_Panel_Name_Hint_AlreadyExistent")
  CodBi_LocalAPIDoc_New_Panel_Name_Hint_AlreadyExistent!: ElementRef;
  /* The {@link HTMLParagraphElement } stating that no elements ending with "_imported" are "_importiert" are allowed. */
  @ViewChild("CodBi_LocalAPIDoc_New_Panel_Name_Hint_Systemidentifier")
  CodBi_LocalAPIDoc_New_Panel_Name_Hint_Systemidentifier!: ElementRef;
  /** Simulates a click on {@link Manager.CodBi_LocalAPIDoc_New_Panel_Add } in order to add a new element. */
  protected onEnter_CodBi_LocalAPIDoc_New_Name() {
    this.CodBi_LocalAPIDoc_New_Panel_Add.nativeElement.click();
  }
  /**
   * Adds the {@link TreeNode }s specified in the given path to the structure {@link toAddTo } inserting the new
   * {@link TreeNode }s into already existing ones (case insensitive).
   *
   * @param path  The {@link TreeNodes } to create.
   * @param addTo The structure the **path**'s {@link TreeNodes } shall be added to. */
  protected addTreeNodes(path: string, addTo: TreeNode<TreeNodeData>[]) {
    let currentNodelevel: TreeNode<TreeNodeData>[] = addTo;

    for (const part of path.split(".")) {
      let existent = false;
      // #region Check for already existing nodes and insert accordingly
      for (const node of currentNodelevel) {
        if (node.label.toLowerCase() === part.toLowerCase()) {
          existent = true;
        }
      }

      if (!existent) {
        currentNodelevel.push({
          label: part,
          data: {
            label: part,
            Description: "",
            globals: [],
            classes: [],
            Parameter: [],
            Notes: "Neu Erstellt",
          },
          children: [],
        });
      }
      // #endregion Check for already existing nodes and insert accordingly
      currentNodelevel = currentNodelevel.find(
        (candidate) => candidate.label.toLowerCase() === part.toLowerCase(),
      ).children;
    }
  }
  // #region Checks
  /**
   * Determines if the specified name of a functionality **toCheck** is already taken.
   *
   * @param toCheck The possibly taken name.
   *
   * @returns TRUE if taken, otherwise FALSE. */
  protected isFunctionalityNameTaken(toCheck: string): boolean {
    return Object.keys(window.CodbiPluginData.detFunctionalities)
      .map((e) => e.toLowerCase())
      .includes(toCheck.toLowerCase());
  }
  /**
   * Determines if the specified name of an elementplaceholder **toCheck** is already taken.
   *
   * @param toCheck The possibly taken name.
   *
   * @returns TRUE if taken, otherwise FALSE. */
  protected isElementPlaceholderNameTaken(toCheck: string): boolean {
    return Object.keys(window.CodbiPluginData.detElementplaceholder)
      .map((e) => e.toLowerCase())
      .includes(toCheck.toLowerCase());
  }
  /**
   * Determines if the specified name of an elementplaceholder **toCheck** is already taken.
   *
   * @param toCheck The possibly taken name.
   *
   * @returns TRUE if taken, otherwise FALSE. */
  protected isStandardNameTaken(toCheck: string): boolean {
    return Object.keys(window.CodbiPluginData.detStandards)
      .map((e) => e.toLowerCase())
      .includes(toCheck.toLowerCase());
  }
  /**
   * Determines whether the specified  **pathAndName** is already taken by a native CodBi-Element.
   *
   * @param pathAndName The **pathAndName** to the possibly already natively defined CodBi-Element.
   *
   * @returns **True** if the specified **pathAndName** is already taken, otherwise **false**. */
  protected isNameTaken(pathAndName: string): boolean {
    const lowerCaseName = pathAndName.toLowerCase();

    return Object.keys(
      window.CodbiPluginData[
        this.activeTab === "Functionality"
          ? "detFunctionalities"
          : this.activeTab === "Elementplaceholder"
            ? "detElementplaceholder"
            : "detStandards"
      ],
    )
      .map((e) => e.toLowerCase())
      .includes(lowerCaseName);
  }
  /**
   * Retrieves the topmost parent {@link TreeNode } of the one to retrieve **from**.
   *
   * @param from The {@link TreeNode } to retrieve the topmost parent from.
   *
   * @returns The requested {@link TreeNode }. */
  protected getTopmostParent(from: TreeNode): TreeNode {
    let current = from;

    while (current.parent !== undefined) {
      current = current.parent;
    }

    return current;
  }
  // #endregion Checks
  // #region Adding Nodes
  /**
   * Adds a new node to the {@link Manager.currentlySelectedTreeNode }'s {@link TreeNode.children }.
   *
   * @param event The {@link Event } received. */
  protected onAddNode(event: Event) {
    INSTANCE.tsCheck<HTMLElement>(
      event.target,
      HTMLElement,
    ).parentElement.parentElement.parentElement.parentElement.parentElement.click();

    const newLabel = this.translocoService.translate("Add.NewNode");

    let newIndex = 0;
    // #region Determine current new node index.
    for (const child of this.currentlySelectedTreeNode.children) {
      if (child.label.indexOf(newLabel) !== -1) {
        const childIndex = Number.parseInt(child.label.replace(newLabel, ""));

        if (childIndex > newIndex) {
          newIndex = childIndex;
        }
      }
    }
    // #endregion Determine current new node index.
    this.currentlySelectedTreeNode.children.push({
      label: `${newLabel}${newIndex + 1}`,
      data: {
        label: `${newLabel}${newIndex + 1}`,
        Description: "",
        globals: [],
        classes: [],
        Parameter: [],
        Notes: this.translocoService.translate("RP.Notes.NewCreation"),
      },
      children: [],
    });

    this.currentlySelectedTreeNode.expanded = true;

    this.synchronized = false;

    this.cdr.markForCheck();
  }
  /**
   * Removes any dots at the end of the input value of {@link Manager.CodBi_LocalAPIDoc_New_Name } prior to adding
   * the new element to the tree of the currently {@link Manager.activeTab }.
   * After that closes the dialog. */
  protected onClick_CodBi_LocalAPIDoc_New_Panel_Add() {
    // #region Remove trailing dot.
    const inputControl = INSTANCE.tsCheck<HTMLInputElement>(
      this.CodBi_LocalAPIDoc_New_Name.nativeElement,
      HTMLInputElement,
    );

    if (inputControl.value[inputControl.value.length - 1] === ".") {
      inputControl.value = inputControl.value.substring(0, inputControl.value.length - 1);
    }
    // #endregion Remove trailing dot.
    // #region Check against CodBi Data.
    if (this.isNameTaken(inputControl.value)) {
      this.CodBi_LocalAPIDoc_New_Panel_Name_Hint_AlreadyExistent.nativeElement.style.display = "block";

      return;
    } else {
      this.CodBi_LocalAPIDoc_New_Panel_Name_Hint_AlreadyExistent.nativeElement.style.display = "none";
    }
    // #endregion Check against CodBi Data.
    // #region Check if Systemidentifier used.
    if (inputControl.value.endsWith("_codbi_import")) {
      this.CodBi_LocalAPIDoc_New_Panel_Name_Hint_Systemidentifier.nativeElement.style.display = "block";

      return;
    } else {
      this.CodBi_LocalAPIDoc_New_Panel_Name_Hint_Systemidentifier.nativeElement.style.display = "none";
    }
    // #endregion Check if Systemidentifier used.
    // #region Add new element to the tree and update it.
    this.addTreeNodes(
      this.CodBi_LocalAPIDoc_New_Name.nativeElement.value.toLowerCase(),
      this.activeTab === "Functionality"
        ? this.items
        : this.activeTab === "Elementplaceholder"
          ? this.itemsElementplaceholder
          : this.itemsStandard,
    );

    this._currentlySelectedTreeNode = this.activeTabItems[this.activeTabItems.length - 1];
    this._currentNodeData = this.activeTabItems[this.activeTabItems.length - 1].data;
    this.synchronized = false;

    this.cdr.markForCheck();
    // #endregion Add new element to the tree and update it.
    // #region Close the dialog.
    this.CodBi_LocalAPIDoc_New.nativeElement.style.display = "none";

    (this.CodBi_LocalAPIDoc.nativeElement as HTMLElement).classList.remove("-submerged");
    // #endregion Close the dialog.
  }
  /**
   * Clears the {@link Manager.formerInput_CodBi_LocalAPIDoc_New_Name }
   * @param event
   */
  protected onClick_CodBi_LocalAPIDoc_Add(event: Event) {
    this.formerInput_CodBi_LocalAPIDoc_New_Name = "";
    this.CodBi_LocalAPIDoc_New.nativeElement.style.display = "flex";
    (this.CodBi_LocalAPIDoc.nativeElement as HTMLElement).classList.add("-submerged");
    this.CodBi_LocalAPIDoc_New_Name.nativeElement.focus();
  }
  // #endregion Create New Element
  // #endregion New Node Dialog
  // #region Removal
  /** */
  @ViewChild("CodBi_LocalAPIDoc_Tree_Label_Remove_Question") CodBi_LocalAPIDoc_Tree_Label_Remove_Question!: ElementRef;
  // #endregion Adding Nodes
  /**
   *
   * @param nodes
   * @param dataToRemove
   * @returns
   */
  protected removeNodeRecursive(nodes: TreeNode[] | undefined, dataToRemove: TreeNode): TreeNode[] {
    if (!nodes) {
      return [];
    }

    const newNodes: TreeNode[] = [];

    for (const node of nodes) {
      if (node.key === dataToRemove.key) {
        continue;
      }

      if (node.children && node.children.length > 0) {
        const filteredChildren = this.removeNodeRecursive(node.children, dataToRemove);

        node.children = filteredChildren;
      }

      newNodes.push(node);
    }

    return newNodes;
  }
  /**
   * Removes the node corresponding to the clicked remove button.
   *
   * @param event The {@link Event } received. */
  protected onDeleteNode(event: Event) {
    // #region Update the currently selected node to be the one corresponding to the clicked remove button.
    const node = INSTANCE.tsCheck<HTMLElement>(event.target, HTMLElement).parentElement.parentElement.parentElement
      .parentElement.parentElement;

    node.click();
    // #endregion Update the currently selected node to be the one corresponding to the clicked remove button.
  }
  // #region Code Deletion
  /** Stores the CodBi-Elements that were removed since the last {@link Manager.enSync }. */
  protected removedElements: Array<{ type: "Functionality" | "Elementplaceholder" | "Standard"; path: string }> = [];
  /** Stores the CodBi-Elements that were renamed since the last {@link Manager.enSync }. */
  protected renamedElements: Array<{
    type: "Functionality" | "Elementplaceholder" | "Standard";
    oldPath: string;
    newPath: string;
  }> = [];
  // #endregion Code Deletion
  // #region Data
  /**
   * Retrieves either {@link window.CodbiPluginData.detFunctionalities }, {@link window.CodbiPluginData.detElementplaceholder },
   * {@link window.CodbiPluginData.detStandards } depending on {@link Manager.activeTab },
   *
   * @returns The current CodBi elements details. */
  protected get currentCodBiElements() {
    return window.CodbiPluginData[
      this.activeTab === "Functionality"
        ? "detFunctionalities"
        : this.activeTab === "Elementplaceholder"
          ? "detElementplaceholder"
          : "detStandards"
    ];
  }
  // #endregion Data
  /**
   * Handles the event when the user confirms the deletion of a node.
   *
   * @param event The {@link Event } received. */
  protected onDeleteNode_OK(event: Event) {
    this.CodBi_LocalAPIDoc_Tree_Label_Remove_Question.nativeElement.style.display = "none";
    if (this.filtering) {
      const formerCurrentlySelectedTreeNode = this.CodBi_LocalAPIDoc_Tree.nativeElement.querySelector(
        '.p-tree-node[ aria-selected = "true"] #CodBi_LocalAPIDoc_Tree_Label',
      );

      if (this.CodBi_LocalAPIDoc_Tree_Component.filteredNodes.length === 1) {
        this.CodBi_LocalAPIDoc_Tree_Component.resetFilter();
      }

      formerCurrentlySelectedTreeNode.click();
    }

    switch (this.activeTab) {
      case "Functionality":
        {
          const paths = this.getTreePaths([this._currentNode]);
          const fullNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);
          const base = this.getTreeNodeBase(this._currentNode);

          this.items = this.removeNodeRecursive(this.items, this._currentNode);

          delete window.CodbiPluginData.detFunctionalities[fullNodePath];
          // #region Remove from FSL
          const toFilter = JSON.parse(`{ "result": ${this.activeTabDocFSL}}`);

          toFilter.result = toFilter.result.filter((e) => {
            for (const toFilterOut of paths) {
              if (e === `${base === "" ? "" : `${base}.`}${toFilterOut}.js` || e === `${fullNodePath}.js`) {
                return false;
              }

              delete window.CodbiPluginData.detFunctionalities[`${base === "" ? "" : `${base}.`}${toFilterOut}`];
            }

            return true;
          });

          this.activeTabDocFSL = JSON.stringify(toFilter.result);

          this.activeTabDocUpdater(this.activeTabDocFSL);
          // #endregion Remove from FSL
          // #region Filter out removed code to be imported en sync.
          for (const toFilterOut of paths) {
            for (const key of this.importedCodeToUpload.keys()) {
              if (key.type === "Functionality" && key.key === toFilterOut) {
                this.importedCodeToUpload.delete(key);
              }
            }
          }
          // #endregion Filter out removed code to be imported en sync.
        }

        break;

      case "Elementplaceholder":
        {
          const paths = this.getTreePaths([this._currentNode]);
          const fullNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);
          const base = this.getTreeNodeBase(this._currentNode);

          this.itemsElementplaceholder = this.removeNodeRecursive(this.itemsElementplaceholder, this._currentNode);

          delete window.CodbiPluginData.detElementplaceholder[fullNodePath];
          // #region Remove from FSL
          const toFilter = JSON.parse(`{ "result": ${this.activeTabDocFSL}}`);

          toFilter.result = toFilter.result.filter((e) => {
            for (const toFilterOut of paths) {
              if (e === `${base === "" ? "" : `${base}.`}${toFilterOut}.js` || e === `${fullNodePath}.js`) {
                return false;
              }

              delete window.CodbiPluginData.detElementplaceholder[`${base === "" ? "" : `${base}.`}${toFilterOut}`];
            }

            return true;
          });

          this.activeTabDocFSL = JSON.stringify(toFilter.result);
          // #region Filter out removed code to be imported en sync.
          for (const toFilterOut of paths) {
            for (const key of this.importedCodeToUpload.keys()) {
              if (key.type === "Elementplaceholder" && key.key === toFilterOut) {
                this.importedCodeToUpload.delete(key);
              }
            }
          }
          // #endregion Filter out removed code to be imported en sync.
          this.activeTabDocUpdater(this.activeTabDocFSL);
          window.CodbiPluginData.updateSVManager(window.CodbiPluginData.fslFunctionalities); // Necessity to update the SVManager, too.
          // #endregion Remove from FSL
        }

        break;

      case "Standard":
        {
          const paths = this.getTreePaths([this._currentNode]);
          const fullNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);
          const base = this.getTreeNodeBase(this._currentNode);

          this.itemsStandard = this.removeNodeRecursive(this.itemsStandard, this._currentNode);

          delete window.CodbiPluginData.detStandards[fullNodePath];
          // #region Remove from FSL
          const toFilter = JSON.parse(`{ "result": ${this.activeTabDocFSL}}`);

          toFilter.result = toFilter.result.filter((e) => {
            for (const toFilterOut of paths) {
              if (e === `${base === "" ? "" : `${base}.`}${toFilterOut}.js` || e === `${fullNodePath}.js`) {
                return false;
              }

              delete window.CodbiPluginData.detStandards[`${base === "" ? "" : `${base}.`}${toFilterOut}`];
            }

            return true;
          });

          this.activeTabDocFSL = JSON.stringify(toFilter.result);

          window.CodbiPluginData.populateStandards();
          // #endregion Remove from FSL
          // #region Filter out removed code to be imported en sync.
          for (const toFilterOut of paths) {
            for (const key of this.importedCodeToUpload.keys()) {
              if (key.type === "Standard" && key.key === toFilterOut) {
                this.importedCodeToUpload.delete(key);
              }
            }
          }
          // #endregion Filter out removed code to be imported en sync.
          this.activeTabDocUpdater(undefined);
        }

        break;
    }
    // #region Remove corresponding code from server.
    for (const path of this.getTreePaths([this.currentlySelectedTreeNode], true)) {
      this.removedElements.push({ type: this.activeTab, path: path });
    }
    // #endregion Remove corresponding code from server.
    if (this.activeTabItems.length !== 0) {
      this._currentlySelectedTreeNode = this.activeTabItems[this.activeTabItems.length - 1];
    } else {
      this._currentlySelectedTreeNode = undefined;
    }

    this.synchronized = false;
  }
  /**
   * Handles the event when the user cancels the deletion of a node.
   *
   * @param event The {@link Event } received.
   */
  protected onDeleteNode_CANCEL(event: Event) {
    this.CodBi_LocalAPIDoc_Tree_Label_Remove_Question.nativeElement.style.display = "none";
  }
  // #endregion Removal
  // #region Code Upload
  /** References the Upload-File-{@link HTMLInputElement }. */
  @ViewChild("CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue")
  CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue!: ElementRef;
  /** References the Sync-Button. */
  @ViewChild("CodBi_LocalAPIDoc_RightPanel_Options_Sync") CodBi_LocalAPIDoc_RightPanel_Options_Sync!: ElementRef;
  /** States whether the "Changed"-Eventlistener for {@link Manager.CodBi_LocalAPIDoc_Tree_Label_Upload_Code } has been registered or not.*/
  protected changedListenerRegistered_CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue = false;
  /**
   * Opens the {@link Manager.CodBi_LocalAPIDoc_Tree_Label_Upload_Code } to select the code to upload.
   *
   * @param event The {@link Event } received. */
  protected onUploadCode(event: Event) {
    this.CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue.nativeElement.value = ""; // So that the listener will fire even when same file was selected again.
    // #region Code Upload
    if (!this.changedListenerRegistered_CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue) {
      this.CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue.nativeElement.addEventListener("change", (event) => {
        const fullNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);
        const file = (event.target as HTMLInputElement).files?.[0];

        if (file) {
          this.synchronizing = true;

          const reader = new FileReader();

          reader.onload = (e) => {
            let fileContent = e.target?.result as string;
            const activeTab = this.activeTab; // Closure.
            // #region Replace window.codbi identifiers with the actual node path.
            const nodePath = fullNodePath.toLowerCase();

            fileContent = fileContent.replace(
              /(window\.codbi\.(?:registerFunctionality|registerEP|extendFunctionality|extendEP))\(\s*(["'`])(?:(?!\2).)*\2/g,
              `$1($2${nodePath}$2`,
            );
            // #endregion Replace window.codbi identifiers with the actual node path.

            this.importedCodeToUpload.set({ type: this.activeTab, key: fullNodePath }, () => {
              return new Promise<void>((resolve, reject) => {
                getJQuery().ajax({
                  url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
                  type: "POST",
                  headers: {
                    "X-Action": "Update Code",
                    "X-ActionDetail": activeTab,
                    "X-Element": fullNodePath,
                  },
                  data: {
                    ToWrite: fileContent,
                  },
                  success: (response) => {
                    window.CodbiPluginData.localCode = `${window.CodbiPluginData.localCode}${window.CodbiPluginData.localCode.length !== 0 ? "," : ""}${activeTab}_${fullNodePath}`;

                    this.cdr.markForCheck();
                    resolve();
                  },
                });
              });
            });

            if (this.currentCodBiElements[fullNodePath] === undefined) {
              this.currentCodBiElements[fullNodePath] = {
                Active: true,
                Description: this.translocoService.translate("Add.NewNode.ViaCodeUpload"),
                // biome-ignore lint/suspicious/noAssignInExpressions: <explanation>
                Code: (this.currentlySelectedTreeNode.data.Code = fileContent),
                local: true,
              };
            }

            if (!this.currentlySelectedTreeNode.data.Description) {
              this.currentlySelectedTreeNode.data.Description =
                this.translocoService.translate("Add.NewNode.ViaCodeUpload");
            }

            switch (activeTab) {
              case "Elementplaceholder": {
                const epArr = JSON.parse(window.CodbiPluginData.fslElementplaceholder) as string[];
                const epEntry = `${fullNodePath}.js`;
                if (!epArr.includes(epEntry)) {
                  epArr.push(epEntry);
                  window.CodbiPluginData.fslElementplaceholder = JSON.stringify(epArr);
                }

                window.CodbiPluginData.updateEPManager(window.CodbiPluginData.fslElementplaceholder);

                break;
              }
              case "Functionality": {
                window.CodbiPluginData.detFunctionalities[fullNodePath].Parameter = {};

                const fnArr = JSON.parse(window.CodbiPluginData.fslFunctionalities) as string[];
                const fnEntry = `${fullNodePath}.js`;
                if (!fnArr.includes(fnEntry)) {
                  fnArr.push(fnEntry);
                  window.CodbiPluginData.fslFunctionalities = JSON.stringify(fnArr);
                }

                window.CodbiPluginData.updateSVManager(window.CodbiPluginData.fslFunctionalities);

                break;
              }
              case "Standard":
                window.CodbiPluginData.detStandards[fullNodePath].classes = {};
                window.CodbiPluginData.detStandards[fullNodePath].globals = {};

                break;
            }

            this.updateNodeToAPIDoc();

            if (this.currentCodBiElements[fullNodePath] !== undefined) {
              this.currentCodBiElements[fullNodePath].Code = this.currentlySelectedTreeNode.data.Code = fileContent;
            }

            this.synchronizing = false;
            this.synchronized = false;

            this.cdr.markForCheck();
          };

          reader.readAsText(file);
        }
      });

      this.changedListenerRegistered_CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue = true;
    }
    // #endregion Code Upload
    this.CodBi_LocalAPIDoc_Tree_Label_UploadCode_Dialogue.nativeElement.click();
  }
  // #endregion Code Upload
  // #region Code Deletion (per node, keeping the node itself)
  /**
   * Deletes the code associated with the currently selected tree node without removing the node.
   *
   * @param event The {@link Event } received. */
  protected onDeleteCode(event: Event) {
    INSTANCE.tsCheck<HTMLElement>(
      event.target,
      HTMLElement,
    ).parentElement.parentElement.parentElement.parentElement.parentElement.click();

    const fullNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);

    // Clear code from the node data.
    if (this.currentlySelectedTreeNode.data) {
      this.currentlySelectedTreeNode.data.Code = undefined;
      this.currentlySelectedTreeNode.data.code = undefined;
    }

    // Clear code from the plugin data reference.
    if (this.currentCodBiElements[fullNodePath]) {
      this.currentCodBiElements[fullNodePath].Code = undefined;
    }

    // Remove any pending upload for this element.
    for (const key of this.importedCodeToUpload.keys()) {
      if (key.type === this.activeTab && key.key === fullNodePath) {
        this.importedCodeToUpload.delete(key);
      }
    }

    // Mark for server-side deletion on next sync.
    this.removedElements.push({ type: this.activeTab, path: fullNodePath });

    // Remove from localCode tracking.
    const localCodeSuffix = `${this.activeTab}_${fullNodePath}`;
    if (window.CodbiPluginData.localCode) {
      window.CodbiPluginData.localCode = window.CodbiPluginData.localCode
        .split(",")
        .filter((entry) => entry !== localCodeSuffix)
        .join(",");
    }

    this.synchronized = false;
    this.cdr.markForCheck();
  }
  // #endregion Code Deletion (per node, keeping the node itself)
  // #endregion Code Upload
  // #region Renaming
  /** Removes all intermediate renaming steps within the specified {@link Array<{ type: string ; oldPath: string; newPath: string }>} **toConsolidate**.
   *
   * @param toConsolidate The {@link Array<{ type: string ; oldPath: string; newPath: string }>} containing all renaming steps to consolidate.
   *
   * @returns The consolidated {@link Array<{ type: string ; oldPath: string; newPath: string }>} with all intermediate renaming steps removed. */
  protected consolidateRenames(
    renames: Array<{ oldPath: string; newPath: string; type: string }>,
  ): Array<{ oldPath: string; newPath: string; type: string }> {
    const finalStateMap = new Map<string, { finalPath: string; type: string }>();
    const reverseMap = new Map<string, string>();

    for (const op of renames) {
      const { oldPath, newPath, type } = op;

      if (reverseMap.has(oldPath)) {
        const originalOldPath = reverseMap.get(oldPath);

        finalStateMap.set(originalOldPath, {
          finalPath: newPath,
          type: type,
        });

        reverseMap.delete(oldPath);
        reverseMap.set(newPath, originalOldPath);
      } else {
        finalStateMap.set(oldPath, {
          finalPath: newPath,
          type: type,
        });
        reverseMap.set(newPath, oldPath);
      }
    }

    const finalRenames: Array<{ oldPath: string; newPath: string; type: string }> = [];
    for (const [originalOldPath, state] of finalStateMap.entries()) {
      if (originalOldPath !== state.finalPath) {
        finalRenames.push({
          oldPath: originalOldPath,
          newPath: state.finalPath,
          type: state.type,
        });
      }
    }

    return finalRenames;
  }
  /**
   *  Provides access to the {@link HTMLParagraphElement } stating that the name chosen for renaming is already taken
   *  by a native CodBi-Element. */
  @ViewChild("CodBi_LocalAPIDoc_Tree_Label_Rename_Hint_AlreadyExistent")
  CodBi_LocalAPIDoc_Tree_Label_Rename_Hint_AlreadyExistent!: ElementRef;
  /**
   * Enables passthrough for the Arrow-Left & -Right key.
   *
   * @param event The received {@link KeyboardEvent }. */
  protected onKeydownRenameInput(event: KeyboardEvent) {
    if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
      event.stopImmediatePropagation();
      event.stopPropagation();

      return;
    }
  }
  /**
   * Updates the {@link Manager.currentlySelectedTreeNode }'s {@link TreeNode.label } and
   * {@link Manager.currentlySelectedTreeNodeEditing } to false, ending editing mode, if the "Enter"-Key is pressed.
   *
   * @param event The received {@link KeyboardEvent }. */
  protected onKeyupRenameInput(event: KeyboardEvent) {
    const lowercaseInputControlValue = INSTANCE.tsCheck<HTMLInputElement>(
      event.target,
      HTMLInputElement,
    ).value.toLowerCase();
    const inputControl = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);
    // #region Suppress invalid characters.
    if (
      (inputControl.value !== "" && !/^[a-zA-Z0-9$][a-zA-Z0-9\-\,$\_]*$/.test(inputControl.value)) ||
      inputControl.value.endsWith("_codbi_import")
    ) {
      inputControl.value = this.formerInput_CodBi_LocalAPIDoc_New_Name;
    } else {
      this.formerInput_CodBi_LocalAPIDoc_New_Name = inputControl.value;
    }
    // #endregion Suppress invalid characters.
    if (event.key === "Enter") {
      this.currentlySelectedTreeNode.label = TYPE.tsCheck<HTMLInputElement>(
        event.target,
        typeof HTMLInputElement,
      ).value;
      this.currentlySelectedTreeNodeEditing = false;
    }
  }
  /**
   *  Gets a {@link boolean } stating whether the {@link Manager.currentlySelectedTerrNode }'s {@link TreeNode.label }
   *  is currently being edited or not. */
  protected get currentlySelectedTreeNodeEditing() {
    // #region Prevent access failures.
    if (
      this.currentlySelectedTreeNode === null ||
      this.currentlySelectedTreeNode === undefined ||
      this.currentlySelectedTreeNode.data === null ||
      this.currentlySelectedTreeNode.data === undefined
    ) {
      return false;
    }
    // #endregion Prevent access failures.
    return this.currentlySelectedTreeNode.data.Editing === undefined
      ? false
      : this.currentlySelectedTreeNode.data.Editing;
  }
  /**
   * Sets the {@link Manager.currentlySelectedTreeNode }'s {@link TreeNode.data.Editing } to the given value, stating
   * whether the name of the node is currently being edited or not.
   *
   * @param toSet The {@link boolean } to set. */
  protected set currentlySelectedTreeNodeEditing(toSet: boolean) {
    if (this.currentlySelectedTreeNode) {
      this.currentlySelectedTreeNode.data.Editing = toSet;
    }
  }
  /**
   *  Stores the result of {@link this.getFullNodePath } with the {@link this.currentlySelectedTreeNode } as the
   *  parameter when {@link onRenameNode } was invoked the last time. */
  protected formerTreeNodePath: string | undefined;
  /**
   * Initiates the renaming of the {@link Manager.currentlySelectedTreeNode } by toggling
   * {@link Manager.currentlySelectedTreeNodeEditing } also focusing the {@link Manager.currentlySelectedTreeNode }.
   *
   * @param event The {@link Event } received. */
  protected onRenameNode(event: Event) {
    INSTANCE.tsCheck<HTMLElement>(
      event.target,
      HTMLElement,
    ).parentElement.parentElement.parentElement.parentElement.parentElement.click();

    this.formerTreeNodePath = this.getFullNodePath(this.currentlySelectedTreeNode);
    this.currentlySelectedTreeNodeEditing = !this.currentlySelectedTreeNodeEditing;

    if (this.currentlySelectedTreeNodeEditing) {
      setTimeout(() => {
        this.CodBi_LocalAPIDoc_Tree_Rename_Input.nativeElement.focus();
      });
    }
  }
  /**
   * Traverses up the tree from the given node, collecting all labels into a string,
   * separated by dots, up to the root.
   *
   * @param node The starting {@link TreeNode}.
   * @returns A string representing the path of labels, separated by dots.
   */
  protected getFullNodePath(node: TreeNode): string {
    let path = node.label || "";
    let parent = node.parent;

    while (parent) {
      path = `${parent.label}.${path}`;
      parent = parent.parent;
    }

    return path;
  }
  /**
   * Retrieves the dotted path to the specified {@link TreeNode } **toGetFrom**.
   *
   * @param toGetFrom The {@link TreeNode } to determine the dotted path leading to it from.
   *
   * @returns The requested dotted path. */
  protected getTreeNodeBase(toGetFrom: TreeNode): string {
    let result = "";

    while (toGetFrom.parent) {
      result = `${toGetFrom.parent.parent ? "." : ""}${toGetFrom.parent.label}${result}`;
      // biome-ignore lint/style/noParameterAssign: OMG!
      toGetFrom = toGetFrom.parent;
    }

    return result;
  }
  /**
   * Traverses a TreeNode array and returns all possible paths from the root to every node in the tree.
   * A path is a dot-separated string of node labels.
   *
   * @param nodes The array of TreeNodes to traverse.
   * @param fullPathMode If true, returns only full paths to leaf nodes; if false, returns relative paths to all nodes.
   *
   * @returns An array of strings, where each string is a full or partial path. */
  protected getTreePaths(nodes: TreeNode[], fullPathMode = false): string[] {
    const allPaths: string[] = [];
    const findPathsRecursive = (node: TreeNode, currentPath: string) => {
      const newPath = currentPath ? `${currentPath}.${node.label}` : (node.label ?? "");

      if (!node.children || node.children.length === 0) {
        allPaths.push(newPath);
      } else {
        allPaths.push(newPath);
      }

      if (node.children && node.children.length > 0) {
        for (const child of node.children) {
          findPathsRecursive(child, newPath);
        }
      }
    };

    if (nodes) {
      for (const node of nodes) {
        if (fullPathMode) {
          const fullPath = this.getFullNodePath(node);

          findPathsRecursive(
            node,
            fullPath.indexOf(".") === -1 ? "" : fullPath.substring(0, fullPath.lastIndexOf(".")),
          );
        } else {
          findPathsRecursive(node, "");
        }
      }
    }

    return allPaths;
  }
  /**
   * Finds a TreeNode within a given array of nodes based on a dot-separated path.
   * The search is case-insensitive.
   *
   * @param nodes The array of TreeNodes to search in.
   * @param pathParts The parts of the path to follow.
   * @returns The found TreeNode, or `undefined` if not found.
   */
  private findNodeInTree(nodes: TreeNode[], pathParts: string[]): TreeNode | undefined {
    if (!nodes) {
      return undefined;
    }
    let currentNodes: TreeNode[] = nodes;
    let foundNode: TreeNode | undefined = undefined;

    for (const part of pathParts) {
      foundNode = currentNodes.find((node) => node.label?.toLowerCase() === part.toLowerCase());
      if (foundNode) {
        currentNodes = foundNode.children || [];
      } else {
        return undefined; // Part of the path not found
      }
    }
    return foundNode;
  }
  /**
   * Finds a TreeNode within the component's trees (`items`, `itemsElementplaceholder`, `itemsStandard`)
   * based on a dot-separated path.
   *
   * @param path The dot-separated path to the node (e.g., "date.frame.celsius").
   * @returns The found TreeNode, or `undefined` if no node matches the path.
   */
  protected findNodeByPath(path: string): TreeNode | undefined {
    const pathParts = path.split(".");

    return (
      this.findNodeInTree(this.items, pathParts) ||
      this.findNodeInTree(this.itemsElementplaceholder, pathParts) ||
      this.findNodeInTree(this.itemsStandard, pathParts)
    );
  }
  /**
   * Gets the full path of the currently selected tree node as a dot-separated string.
   *
   * @returns A string representing the full path of the currently selected tree node. */
  public get currentlySelectedTreeNodePath(): string {
    return this.getFullNodePath(this.currentlySelectedTreeNode);
  }
  /**
   * Gets the currently selected tree node's API reference object corresponding to the {@link Manager.activeTab }.
   *
   * @returns The API reference object for the currently selected tree node.
   */
  public get currentlySelectedTreeNodeAPIRef() {
    return this.activeTabDocRef[this.currentlySelectedTreeNodePath];
  }
  /**
   * Converts a {@link TreeNode } to an object representation, suitable for API documentation.
   *
   * @param node The {@link TreeNode } to convert.
   * @param type The type of the resulting object, which can be "Functionality", "Elementplaceholder", or "Standard".
   *
   * @returns The requested object representation of the {@link TreeNode }. */

  // biome-ignore lint/suspicious/noExplicitAny: <explanation>
  convertSingleNode(node: TreeNode, type: "Functionality" | "Elementplaceholder" | "Standard"): any {
    // biome-ignore lint/suspicious/noExplicitAny: <explanation>
    const result: any = {};
    const nodeData: TreeNodeData = node.data ?? ({} as TreeNodeData);

    if (type === "Standard") {
      result.Description = nodeData.Description ?? "";
      result.globals = nodeData.globals && nodeData.globals.length !== 0 ? this.arrayToObject(nodeData.globals) : [];
      result.classes = nodeData.classes && nodeData.classes.length !== 0 ? this.arrayToObject(nodeData.classes) : [];
      result.GlobalPrompts = this.arrayToPromptObject(nodeData.globals);
      result.ClassPrompts = this.arrayToPromptObject(nodeData.classes);
    } else {
      result.Description = nodeData.Description ?? "";
      result.Parameter =
        nodeData.Parameter && nodeData.Parameter.length !== 0
          ? this.arrayToObject(nodeData.Parameter ? nodeData.Parameter : [])
          : [];
      result.globals = nodeData.globals && nodeData.globals.length !== 0 ? this.arrayToObject(nodeData.globals) : [];
      result.ParameterPrompts = this.arrayToPromptObject(nodeData.Parameter);
      result.GlobalPrompts = this.arrayToPromptObject(nodeData.globals);
      result.Summary = this.normalizeSummary(nodeData.Summary);
      // #region Persist the (typed) parameter metadata for the designer's config panel.
      if (type === "Functionality") {
        result.parameters = this.parametersToTypeMeta(nodeData.Parameter);
      }
      // #endregion Persist the (typed) parameter metadata for the designer's config panel.
      // #region Persist the (typed) Element-Placeholder parameter signature for the EP builder.
      if (type === "Elementplaceholder") {
        result.Signature = this.parametersToSignature(nodeData.Parameter);
      }
      // #endregion Persist the (typed) Element-Placeholder parameter signature for the EP builder.
    }

    result.CondensedPrompt = nodeData.CondensedPrompt ?? "";
    result.DetailedPrompt = nodeData.DetailedPrompt ?? "";

    return result;
  }
  /**
   * Stores the path and name of an already taken local CodBi-Element in order to be able to display it in an
   * error message. */
  protected alreadyTakenName: string = "";
  /**
   * Gets the currently active tab's documentation reference object.
   *
   * @returns The documentation reference object for the active tab. */
  public get activeTabDocRef(): object {
    return window[this.docPath][
      this.activeTab === "Functionality"
        ? "detFunctionalities"
        : this.activeTab === "Elementplaceholder"
          ? "detElementplaceholder"
          : "detStandards"
    ];
  }
  /**
   * Gets either the file listing, element placeholder, or functionality depending on the currently
   * {@link Manager.activeTab }. */
  public get activeTabDocFSL(): string {
    return window[this.docPath][
      this.activeTab === "Functionality"
        ? "fslFunctionalities"
        : this.activeTab === "Elementplaceholder"
          ? "fslElementplaceholder"
          : "fileListing"
    ];
  }
  /**
   * Gets the currently active external component updater.
   *
   * @returns The requested external component updater. */
  public get activeTabDocUpdater(): (options: string | undefined) => void {
    return window[this.docPath][
      this.activeTab === "Functionality"
        ? "updateSVManager"
        : this.activeTab === "Elementplaceholder"
          ? "updateEPManager"
          : "populateStandards"
    ];
  }
  /**
   * Sets either the file listing, element placeholder, or functionality list depending on the currently
   * {@link Manager.activeTab }. */
  public set activeTabDocFSL(toSet: string) {
    window[this.docPath][
      this.activeTab === "Functionality"
        ? "fslFunctionalities"
        : this.activeTab === "Elementplaceholder"
          ? "fslElementplaceholder"
          : "fileListing"
    ] = toSet;
  }
  /**
   * Updates the {@link Manager.currentlySelectedTerrNode }'s {@link TreeNode.label } and
   * {@link Manager.currentlySelectedTreeNodeEditing } to false, ending editing mode.
   *
   * @param event The {@link Event } received. */
  protected onBlurRenameInput(event: Event) {
    // #region Do nothing if the name wasn't changed.
    if (this.currentlySelectedTreeNode.label.toLowerCase() === this.formerInput_CodBi_LocalAPIDoc_New_Name) {
      this.currentlySelectedTreeNodeEditing = false;

      return;
    }
    // #endregion Do nothing if the name wasn't changed.
    // #region Do nothing if there's already an element with the same name on the same level.
    const input = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);

    input.value = input.value.toLowerCase();

    for (const children of this.currentlySelectedTreeNode.parent === undefined
      ? this.currentItems
      : (this.currentlySelectedTreeNode.parent?.children ?? [])) {
      if (
        children !== this.currentlySelectedTreeNode &&
        children.label.toLowerCase() ===
          INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).value.toLowerCase()
      ) {
        this.CodBi_LocalAPIDoc_Tree_Label_Rename_Hint_AlreadyExistent.nativeElement.style.display = "block";

        input.focus();

        setTimeout(() => {
          this.CodBi_LocalAPIDoc_Tree_Label_Rename_Hint_AlreadyExistent.nativeElement.style.display = "none";
        }, 2000);
        return;
      }
    }
    // #endregion Do nothing if there's already an element with the same name on the same level.
    // #region Mark element for code file renaming.
    this.renamedElements.push({
      type: this.activeTab,
      oldPath: this.formerTreeNodePath,
      newPath: `${this.formerTreeNodePath.indexOf(".") === -1 ? "" : this.formerTreeNodePath.substring(0, this.formerTreeNodePath.lastIndexOf(".") + 1)}${INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).value}`,
    });

    for (const child of this.retrieveChildnodes(this.currentlySelectedTreeNode)) {
      this.renamedElements.push({
        type: this.activeTab,
        oldPath: this.getFullNodePath(child),
        newPath: this.getFullNodePath(child).replace(
          this.formerTreeNodePath,
          `${this.formerTreeNodePath.indexOf(".") === -1 ? "" : this.formerTreeNodePath.substring(0, this.formerTreeNodePath.lastIndexOf(".") + 1)}${INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).value}`,
        ),
      });
    }
    // #endregion Mark element for code file renaming.
    // #region Build new path
    const newPathBuild: Array<string> = this.currentlySelectedTreeNodePath.split(".");

    newPathBuild[newPathBuild.length - 1] = input.value;

    const newPath = newPathBuild.join(".");
    // #endregion Build new path
    // #region Determine the CodBi-Data to change
    const currentCodBiData =
      window.CodbiPluginData[
        this.activeTab === "Functionality"
          ? "detFunctionalities"
          : this.activeTab === "Elementplaceholder"
            ? "detElementplaceholder"
            : "detStandards"
      ];
    // #endregion Determine the CodBi-Data to change
    // #region Create new entries and remove former ones.
    for (const element in currentCodBiData) {
      if (element === this.currentlySelectedTreeNodePath) {
        currentCodBiData[`${element.replace(this.currentlySelectedTreeNodePath, newPath)}`] = currentCodBiData[element];

        delete currentCodBiData[element];
      } else {
        if (currentCodBiData[element].local) {
          if (
            element.indexOf(this.currentlySelectedTreeNodePath) === 0 &&
            element[this.currentlySelectedTreeNodePath.length] === "."
          ) {
            if (
              element.lastIndexOf(".") !== -1 &&
              element.indexOf(this.currentlySelectedTreeNodePath) !== 0 &&
              element.lastIndexOf(".") + 1 < newPath.length
            ) {
              continue;
            }

            currentCodBiData[`${element.replace(this.currentlySelectedTreeNodePath, newPath)}`] =
              currentCodBiData[element];

            delete currentCodBiData[element];
          }
        }
      }
    }
    // #endregion Create new entries and remove former ones.
    // #region Update Code property identifiers to reflect new paths.
    for (const element in currentCodBiData) {
      const entry = currentCodBiData[element];

      if (entry.Code && entry.local) {
        entry.Code = entry.Code.replace(
          /(window\.codbi\.(?:registerFunctionality|registerEP|extendFunctionality|extendEP))\(\s*(["'`])(?:(?!\2).)*\2/g,
          `$1($2${element}$2`,
        );
      }
    }
    // #endregion Update Code property identifiers to reflect new paths.
    // #region Recreate corresponding FSL properly.
    const jsonCurrentTabDocFSL = JSON.parse(this.activeTabDocFSL);

    for (let i = 0; i < jsonCurrentTabDocFSL.length; i++) {
      const lcJSONCurrentTabDocFSL = jsonCurrentTabDocFSL[i].toLowerCase();
      const lcCurrentlySelectedTreeNodePath = this.currentlySelectedTreeNodePath.toLowerCase();
      // #region Replace only if the [currentlySelectedTreeNodePath] is the element and not just a part of it.
      if (jsonCurrentTabDocFSL[i].toLowerCase() === `${this.currentlySelectedTreeNodePath.toLowerCase()}.js`) {
        jsonCurrentTabDocFSL[i] = jsonCurrentTabDocFSL[i].replace(this.currentlySelectedTreeNodePath, newPath);
      } else {
        if (
          lcJSONCurrentTabDocFSL.indexOf(".") !== -1 &&
          jsonCurrentTabDocFSL[i].toLowerCase() !== `${this.currentlySelectedTreeNodePath.toLowerCase()}.js` &&
          lcJSONCurrentTabDocFSL
            .substring(0, lcJSONCurrentTabDocFSL.lastIndexOf("."))
            .indexOf(lcCurrentlySelectedTreeNodePath) !== -1 &&
          lcJSONCurrentTabDocFSL.replace(".js", "").lastIndexOf(".") !==
            lcCurrentlySelectedTreeNodePath.lastIndexOf(".")
        ) {
          jsonCurrentTabDocFSL[i] = jsonCurrentTabDocFSL[i].replace(this.currentlySelectedTreeNodePath, newPath);
        }
      }
      // #endregion Replace only if the [currentlySelectedTreeNodePath] is the element and not just a part of it.
    }

    this.activeTabDocFSL = JSON.stringify(jsonCurrentTabDocFSL);

    switch (this.activeTab) {
      case "Functionality":
        window.CodbiPluginData.updateSVManager(this.activeTabDocFSL);

        break;
      case "Elementplaceholder":
        window.CodbiPluginData.updateEPManager(this.activeTabDocFSL);

        break;
      case "Standard":
        window.CodbiPluginData.populateStandards();

        break;
    }
    // #endregion Recreate corresponding FSL properly.
    this.synchronized = false;
    this.currentlySelectedTreeNode.data.label = this.currentlySelectedTreeNode.label =
      INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).value;
    this.currentlySelectedTreeNodeEditing = false;
  }
  // #endregion Renaming
  // #region Create New Element
  /**
   * Stores the formerly inputted value of {@link Manager.CodBi_LocalAPIDoc_New_Name } in order to restore it
   * whenever an invalid character was entered. */
  protected formerInput_CodBi_LocalAPIDoc_New_Name: string = "";
  /** Stores the label's original value that was the current one when the renaming button was clicked. */
  protected formerInput_CodBi_LocalAPIDoc_New_Name_Original: string = "";
  /**
   * Checks whether the new input of {@link Manager.CodBi_LocalAPIDoc_New_Name } is valid restoring to the
   * {@link Manager.formerInput_CodBi_LocalAPIDoc_New_Name } if not or updating the mentioned property, if so.
   *
   * @param event The {@link Event } that triggered this method. */
  protected onInput_CodBi_LocalAPIDoc_New_Name(event: Event) {
    this.CodBi_LocalAPIDoc_New_Panel_Name_Hint_AlreadyExistent.nativeElement.style.display = "none";

    const inputControl = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);
    // #region Suppress invalid characters.
    if (!/^([a-zA-Z$][\-a-zA-Z0-9$\_]*\.)*[a-zA-Z$\_]*(\.)?$/.test(inputControl.value)) {
      inputControl.value = this.formerInput_CodBi_LocalAPIDoc_New_Name;
    } else {
      this.formerInput_CodBi_LocalAPIDoc_New_Name = inputControl.value;
    }
    // #endregion Suppress invalid characters.
  }
  // #endregion Create New Element
  // #endregion Node Management
  /**
   * Gets the {@link Manager.currentlySelectedTreeNode }'s notes.
   *
   * @returns The requested notes. */
  get notes() {
    return this.currentlySelectedTreeNode?.data ? this.currentlySelectedTreeNode.data.Notes : "";
  }
  /**
   * Sets the notes of the {@link Manager.currentlySelectedTreeNode }.
   *
   * @param notes The notes to set. */
  set notes(toSet: string) {
    if (this.currentlySelectedTreeNode?.data) {
      this.currentlySelectedTreeNode.data.Notes = toSet;
    }
  }
  /** Stores the Base-URL. */
  @Input()
  public baseurl: string = "";
  // #region Import
  /** Handles the click on the right panel's import button by simulating a click on {@link Manager.CodBi_LocalAPIDoc_RightPanel_Options_Import_Dialogue }. */
  onImport() {
    this.CodBi_LocalAPIDoc_RightPanel_Options_Import_Dialogue.nativeElement.click();
  }
  // #endregion Import
  // #region Export
  /** Handles the click on the right panel's export button. */
  onExport() {
    // #region Generate data to export.
    const localNodeData = {
      detFunctionalities: this.convertNodes(this.items),
      detElementplaceholder: this.convertNodes(this.itemsElementplaceholder),
      detStandards: this.convertStandardNodes(this.itemsStandard),
    };

    // Attach the JavaScript of every element from the live registry (mirroring `enSync`), then drop
    // the entries that still have none — parent / container path segments such as the `Lokaler` of
    // `Lokaler.Rechner` have no code and must not be exported (applying them is senseless).
    this.preserveCodeInSync(localNodeData);
    this.dropCodeLess(localNodeData);
    const filelistings = this.enrichData(window[this.docPath], localNodeData);
    const toExport = JSON.stringify({
      fslFunctionalities: filelistings.fslFunctionalities,
      detFunctionalities: localNodeData.detFunctionalities,
      fslElementplaceholder: filelistings.fslElementplaceholder,
      detElementplaceholder: localNodeData.detElementplaceholder,
      detStandards: localNodeData.detStandards,
      fileListing: filelistings.fileListing,
    });
    // #endregion Generate data to export.
    // #region Setup downloader
    const blob = new Blob([toExport], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");

    a.href = url;
    a.download = "CodBi / Local API-Documentation.json";
    // #endregion Setup downloader
    // #region Activate download & clean up
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);

    URL.revokeObjectURL(url);
    // #endregion Activate download & clean up
  }
  // #endregion Export
  // #region Synchronization
  /** Stores a {@link boolean } stating whether this {@link Manager } is currently synchronized or not. */
  public synchronized = true;
  /** Stores a {@link boolean } stating whether this {@link Manager } is currently synchronizing or not. */
  public synchronizing = false;
  /** Stores whether the current user is allowed to trigger synchronization. */
  public syncAllowed = false;
  /** Marks this {@link Manager } as not to {@link Manager.synchronized }. */
  protected onBlurNotes() {
    this.synchronized = false;
  }
  /**
   * Converts an {@link Array } of { Name: string; Description: string }s into an {@link object } having
   * properties named as the objects in the array and got their value as their **Description**.
   *
   * @param toConvert The {@link Array } of { Name: string; Description: string }s to convert.
   *
   * @returns The requested {@link object }. */
  arrayToObject(toConvert: ApiParameter[] | undefined) {
    const result = {};

    for (const element of toConvert ?? []) {
      result[element.Name] = this.classDescriptionOf(element.Description);
    }

    return result;
  }
  /**
   * Normalises an incoming CSS-class value to its plain string description.
   *
   * Under the optimised shape emitted by the build-time generator a class value may be an
   * {@link object } `{ description, formelementtypes }`; the manager only edits string descriptions
   * and has no UI to set per-class form-element types, so such values are squashed down to their
   * description (fail-open) whenever they cross an import/export boundary.
   *
   * @param value The raw class value (a description {@link string } or an optimised object).
   *
   * @returns The plain string description. */
  protected classDescriptionOf(value: unknown): string {
    if (typeof value === "string") {
      return value;
    }
    if (typeof value === "object" && value !== null) {
      return (value as { description?: string }).description ?? "";
    }
    return value == null ? "" : String(value);
  }
  /**
   * Converts an array of {@link ApiParameter }s into a map of **name → prompt**, skipping entries
   * without a non-blank prompt. Used to persist the detailed prompts of parameters, global
   * variables and CSS classes within the local API-Documentation.
   *
   * @param toConvert The {@link ApiParameter } array to convert.
   *
   * @returns The requested **name → prompt** map. */
  arrayToPromptObject(toConvert: ApiParameter[] | undefined): { [key: string]: string } {
    const result: { [key: string]: string } = {};

    for (const element of toConvert ?? []) {
      const prompt = element?.Prompt?.trim();
      if (prompt) {
        result[element.Name] = prompt;
      }
    }

    return result;
  }
  /**
   * Builds the typed **E**lement-**P**laceholder signature persisted alongside an EP's parameters. The
   * index is taken from the parameter's **Name** (which holds the numeric index for EPs).
   *
   * @param toConvert The {@link ApiParameter } array of the EP.
   *
   * @returns The {@link ApiSignature } to persist. */
  parametersToSignature(toConvert: ApiParameter[] | undefined): ApiSignature {
    const params: Array<ApiSignatureParam> = [];

    for (const element of toConvert ?? []) {
      const parsedIndex = Number.parseInt(element.Name, 10);
      const options = this.parseParameterOptions(element.Options);

      params.push({
        index: Number.isNaN(parsedIndex) ? params.length + 1 : parsedIndex,
        name: Number.isNaN(parsedIndex) ? element.Name : undefined,
        type: element.Type && element.Type !== "" ? element.Type : "any",
        optional: element.Optional ?? false,
        variadic: element.Variadic ?? false,
        options,
        description: element.Description,
      });
    }

    params.sort((a, b) => (a.index ?? 0) - (b.index ?? 0));

    return { params, returnType: "any", source: "manager" };
  }
  /**
   * Splits the option list of a parameter row into the persisted `options` array.
   *
   * The options are edited in a textarea, so the text is split on COMMAS **and** on line breaks
   * (`\r\n`, `\r`, `\n`) — a list pasted or typed one-option-per-line therefore yields the same
   * array as a comma-separated one, and no `\r`/`\n` can ever end up inside a persisted option.
   *
   * @param raw The raw options text (e.g. "Central, Unity, Outskirts" or "Central\nUnity\nOutskirts").
   *
   * @returns The trimmed, non-empty options, or **undefined** when none were entered. */
  private parseParameterOptions(raw: string | undefined): Array<string> | undefined {
    const options = String(raw ?? "")
      .split(/[,\r\n]+/)
      .map((entry) => entry.trim())
      .filter((entry) => entry !== "");

    return options.length > 0 ? options : undefined;
  }
  /**
   * Builds the per-parameter TYPE metadata (`parameters`) persisted alongside a CodBi-Functionality's
   * parameters. Mirrors the Element-Placeholder `Signature` channel so the designer's config panel can
   * render a type-appropriate editor per parameter (checkbox, number box, dropdown, text). Empty
   * (or `{}`) when no parameter declares a datatype.
   *
   * @param toConvert The {@link ApiParameter } array to scan.
   *
   * @returns The **name → { type }** map to persist. */
  parametersToTypeMeta(toConvert: ApiParameter[] | undefined): {
    [name: string]: { type: string; options?: Array<string> };
  } {
    const result: { [name: string]: { type: string; options?: Array<string> } } = {};
    for (const element of toConvert ?? []) {
      if (element?.Name && element.Type && element.Type !== "") {
        const options = this.parseParameterOptions(element.Options);
        result[element.Name] = options ? { type: element.Type, options } : { type: element.Type };
      }
    }
    return result;
  }
  /**
   * Folds a persisted **E**lement-**P**laceholder {@link ApiSignature } back onto the parameter rows so
   * the manager shows the stored datatypes.
   *
   * @param params    The parameter rows to enrich (index held in **Name**).
   * @param signature The persisted signature, if any. */
  applySignatureToParameters(params: ApiParameter[], signature: ApiSignature | undefined): void {
    if (!signature?.params) {
      return;
    }

    const byIndex = new Map<number, ApiSignatureParam>();

    for (const spec of signature.params) {
      byIndex.set(spec.index ?? byIndex.size + 1, spec);
    }

    for (const param of params) {
      const parsedIndex = Number.parseInt(param.Name, 10);
      const spec = Number.isNaN(parsedIndex) ? undefined : byIndex.get(parsedIndex);

      if (spec) {
        param.Type = spec.type ?? "any";
        param.Optional = spec.optional ?? false;
        param.Variadic = spec.variadic ?? false;
        param.Options = spec.options?.join(", ");

        if ((param.Description === undefined || param.Description === "") && spec.description) {
          param.Description = spec.description;
        }
      }
    }
  }
  /**
   * Folds a persisted `parameters` type metadata (`{ name → { type } }`) back onto the parameter
   * rows so the manager shows the stored datatypes — mirroring {@link applySignatureToParameters }
   * for CodBi-Functionalities (whose names are the parameter names rather than numeric indexes).
   *
   * @param params     The parameter rows to enrich.
   * @param typeMeta   The persisted per-parameter type metadata, if any. */
  applyTypeMetaToParameters(
    params: ApiParameter[],
    typeMeta: { [name: string]: { type?: string; options?: Array<string> } } | undefined,
  ): void {
    if (!typeMeta) {
      return;
    }

    for (const param of params) {
      const meta = typeMeta[param.Name];
      if (meta?.type) {
        param.Type = meta.type;
      }
      if (meta?.options && meta.options.length > 0) {
        param.Options = meta.options.join(", ");
      }
    }
  }
  /** The datatypes selectable for **E**lement-**P**laceholder parameters. */
  parameterTypes: Array<string> = ["any", "string", "number", "boolean", "array", "object", "date", "enum"];
  /**
   * Convert a tree node reflecting a CodBi Standard Configuration into an {@link object } reflecting one.
   *
   * @param toExtractFrom The {@link TreeNode } to get the data for the resulting object from.
   * @param base          The parent's {@link string } path (for recursion only).
   *
   * @returns The object corresponding to the {@link TreeNode } {@link toExtractFrom }. */
  convertStandardNodes(toExtractFrom: TreeNode[], base: string | undefined = undefined): object {
    const result = {};
    // #region Conversion
    for (const node of toExtractFrom) {
      // #region Fill in necessary structures.
      if (node.data.globals === undefined) {
        node.data.globals = [];
      }

      if (node.data.classes === undefined) {
        node.data.classes = [];
      }
      // #endregion Fill in necessary structures.
      result[`${base ? `${base}.` : ""}${node.label}`] = {
        Description: node.data ? node.data.Description : "",
        globals: node.data ? this.arrayToObject(node.data.globals) : [],
        classes: node.data ? this.arrayToObject(node.data.classes) : [],
        CondensedPrompt: node.data?.CondensedPrompt ?? "",
        DetailedPrompt: node.data?.DetailedPrompt ?? "",
        GlobalPrompts: node.data ? this.arrayToPromptObject(node.data.globals) : {},
        ClassPrompts: node.data ? this.arrayToPromptObject(node.data.classes) : {},
      };

      if (node.children) {
        const extractedChildren = this.convertStandardNodes(
          node.children,
          base === undefined ? node.label : `${base}.${node.label}`,
        );

        for (const child in extractedChildren) {
          result[child] = extractedChildren[child];
        }
      }
    }
    // #endregion Conversion
    return result;
  }
  /**
   * Joins the source API-Doc with the destination one.
   *
   * @param destination The source API-Doc.
   * @param source      The destination API-Doc.
   *
   * @returns The FSLs of the functionalities, elementplaceholder and standards. */
  protected enrichData(destination, source) {
    const result = {
      fslFunctionalities: [],
      fslElementplaceholder: [],
      fileListing: [],
    };
    // #region Functionalities
    for (const element in source.detFunctionalities) {
      const lcElementName = element.toLowerCase();

      if (source.detFunctionalities[lcElementName] === undefined) {
        continue;
      }
      // #region Omit elements that are just path segments without any description.
      if (source.detFunctionalities[element].Description === "") {
        continue;
      }
      // #endregion Omit elements that are just path segments without any description.
      if (destination.detFunctionalities[lcElementName]) {
        if (source.detFunctionalities[lcElementName]) {
          source.detFunctionalities[lcElementName].Code = destination.detFunctionalities[lcElementName].Code;
        } else {
          source.detFunctionalities[lcElementName] = destination.detFunctionalities[lcElementName];
        }
      }

      document.querySelector('div[is = "xc-epmanager"]').setAttribute(
        "options",
        JSON.parse(
          `${destination.fslFunctionalities.substring(0, destination.fslFunctionalities.length - 1)},\"${element}.js\"]`,
        )
          .map((file: string) => {
            return file.lastIndexOf(".") !== -1 ? file.substring(0, file.lastIndexOf(".")) : file;
          })
          .join(","),
      );

      result.fslFunctionalities.push(`${element}.js`);

      destination.detFunctionalities[lcElementName] = source.detFunctionalities[element];
      destination.detFunctionalities[lcElementName].local = true;
    }
    // #endregion Functionalities
    // #region Elementplaceholder
    for (const element in source.detElementplaceholder) {
      const lcElementName = element.toLowerCase();

      if (source.detElementplaceholder[lcElementName] === undefined) {
        continue;
      }
      // #region Omit elements that are just path segments without any description.
      if (source.detElementplaceholder[element].Description === "") {
        continue;
      }
      // #endregion Omit elements that are just path segments without any description.
      if (destination.detElementplaceholder[lcElementName]) {
        if (source.detElementplaceholder[lcElementName]) {
          source.detElementplaceholder[lcElementName].Code = destination.detElementplaceholder[lcElementName].Code;
        } else {
          source.detElementplaceholder[lcElementName] = destination.detElementplaceholder[lcElementName];
        }
      }

      document.querySelector('div[is = "xc-epmanager"]').setAttribute(
        "epoptions",
        JSON.parse(
          `${destination.fslElementplaceholder.substring(0, destination.fslElementplaceholder.length - 1)},\"${element}.js\"]`,
        )
          .map((file: string) => {
            return file.lastIndexOf(".") !== -1 ? file.substring(0, file.lastIndexOf(".")) : file;
          })
          .join(","),
      );
      result.fslElementplaceholder.push(`${element}.js`);

      destination.detElementplaceholder[lcElementName] = source.detElementplaceholder[element];
      destination.detElementplaceholder[lcElementName].local = true;
    }
    // #endregion Elementplaceholder
    // #region Standards
    for (const element in source.detStandards) {
      const lcElementName = element.toLowerCase();

      if (source.detStandards[lcElementName] === undefined) {
        continue;
      }
      // #region Omit elements that are just path segments without any description.
      if (source.detStandards[element].Description === "") {
        continue;
      }
      // #endregion Omit elements that are just path segments without any description.
      if (destination.detStandards[lcElementName]) {
        if (source.detStandards[lcElementName]) {
          source.detStandards[lcElementName].Code = destination.detStandards[lcElementName].Code;
        } else {
          source.detStandards[lcElementName] = destination.detStandards[lcElementName];
        }
      }
      destination.fileListing = `${destination.fileListing.substring(0, destination.fileListing.length - 1)},\"${element}.js\"]`;

      result.fileListing.push(`${element}.js`);

      destination.detStandards[lcElementName] = source.detStandards[element];
      destination.detStandards[lcElementName].local = true;
    }
    // #endregion Elementplaceholder
    return {
      fslFunctionalities: JSON.stringify(result.fslFunctionalities),
      fslElementplaceholder: JSON.stringify(result.fslElementplaceholder),
      fileListing: JSON.stringify(result.fileListing),
    };
  }
  /**
   * Re-attaches every synced entry's `Code` from the designer's LIVE registry
   * (`window.CodbiPluginData.det*`), which `LocalDocInterface` fills from the API-doc's `Code` action.
   *
   * The runtime loads an element's JavaScript from the `"<detail>_<name>"` row, but the manager's code
   * editor and the Export read it from the DOCUMENTATION ENTRY. [`Manager.convertNodes()`](src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/manager/manager.ts:2268)
   * does not know that field, so every synchronisation used to DROP the code from the stored
   * documentation — after the next designer reload the code editor of a locally committed element was
   * empty again (the reported "no code supplied for the generated functionality").
   *
   * @param localNodeData The freshly converted entries that are about to be stored.
   */
  /**
   * Whether a path queued in {@link Manager.removedElements } still EXISTS in the documentation that is
   * about to be stored.
   *
   * The queue is only flushed on a synchronisation, so it can go stale: a local element the Form
   * Assistant commits after the user deleted it (or one that is deleted and re-created) leaves an entry
   * behind whose code row no longer must be deleted — flushing it blindly removed the FRESHLY stored
   * code of the re-created element (the reported "the change was applied, then the element was gone").
   *
   * @param localNodeData The converted documentation about to be stored.
   * @param toDelete The queued path.
   */
  private isStillDocumented(
    localNodeData: { detFunctionalities: object; detElementplaceholder: object; detStandards: object },
    toDelete: { type: string; path: string },
  ): boolean {
    const registry =
      toDelete.type === "Functionality"
        ? localNodeData.detFunctionalities
        : toDelete.type === "Elementplaceholder"
          ? localNodeData.detElementplaceholder
          : localNodeData.detStandards;
    const wanted = String(toDelete.path ?? "")
      .trim()
      .toLowerCase();

    if (wanted === "") {
      return false;
    }

    return Object.keys(registry as Record<string, unknown>).some((key) => key.trim().toLowerCase() === wanted);
  }
  private preserveCodeInSync(localNodeData: {
    detFunctionalities: object;
    detElementplaceholder: object;
    detStandards: object;
  }): void {
    const live = window.CodbiPluginData as unknown as
      | Record<string, Record<string, { Code?: unknown }> | undefined>
      | undefined;

    const merge = (target: object, registryKey: string): void => {
      const registry = live?.[registryKey];

      if (registry === undefined) {
        return;
      }

      const entries = target as Record<string, Record<string, unknown>>;

      for (const key of Object.keys(entries)) {
        const code = registry[key]?.["Code"];

        if (typeof code === "string" && code !== "") {
          entries[key]["Code"] = code;
        }
      }
    };

    merge(localNodeData.detFunctionalities, "detFunctionalities");
    merge(localNodeData.detElementplaceholder, "detElementplaceholder");
    merge(localNodeData.detStandards, "detStandards");
  }

  /**
   * Removes the pure PATH SEGMENTS of the converted documentation: entries that neither carry a code
   * body nor a description.
   *
   * Parent / container nodes (e.g. the `Lokaler` of `Lokaler.Rechner`) only exist to structure the
   * tree, so they must not be offered as applicable functionalities nor exported.
   *
   * An entry with a DESCRIPTION is a real, documented element and is NEVER dropped - even when its
   * `Code` is not inlined in the JSON, because the JavaScript may live in the separate
   * `<detail>_<element>` code row (see `preserveCodeInSync`). Deleting on "no code" alone treated such
   * an element as garbage and destroyed it. `enrichData` uses the very same predicate (empty
   * `Description`) to keep path segments out of the option lists.
   *
   * Only the EXPORT path may call this; the write path must never prune (see `enSync`).
   *
   * @param localNodeData The freshly converted entries that are about to be exported.
   */
  private dropCodeLess(localNodeData: {
    detFunctionalities: object;
    detElementplaceholder: object;
    detStandards: object;
  }): void {
    const drop = (entries: object | undefined): void => {
      if (entries === undefined) {
        return;
      }
      // Typed as a two-property shape rather than a plain index signature, so the two flags can be
      // read with dot-notation (TS4111 forbids that on an index signature).
      const record = entries as Record<string, { Code?: unknown; Description?: unknown } | undefined>;
      for (const key of Object.keys(record)) {
        const entry = record[key];
        const hasCode = typeof entry?.Code === "string" && entry.Code.trim() !== "";
        const isPathSegment = typeof entry?.Description !== "string" || entry.Description.trim() === "";

        if (!hasCode && isPathSegment) {
          delete record[key];
        }
      }
    };

    drop(localNodeData.detFunctionalities);
    drop(localNodeData.detElementplaceholder);
    drop(localNodeData.detStandards);
  }
  /**
   *  Loads {@link Manager.items }, {@link Manager.itemsElementplaceholder } & {@link Manager.itemsStandard } up to
   *  the CodBi-Plugin's storage using its middleware prior to setting {@link Manager.synchronized } and
   *  {@link Manager.synchronizing } appropriately. */
  protected async enSync() {
    // #region Generate data to sync.
    const localNodeData = {
      detFunctionalities: this.convertNodes(this.items),
      detElementplaceholder: this.convertNodes(this.itemsElementplaceholder),
      detStandards: this.convertStandardNodes(this.itemsStandard),
    };

    // The stored documentation must keep the JavaScript of every element, otherwise the manager's
    // code editor (and Export) lose it on the next sync — see `preserveCodeInSync`.
    //
    // ORDER IS CRITICAL: it MUST run BEFORE `dropCodeLess`. The code of an element is not always
    // inlined in the stored documentation — older builds (and everything the plugin stored before
    // `preserveCodeInSync` existed) keep it in the separate `<detail>_<element>` code rows and only
    // materialise it into the designer's live registry (`window.CodbiPluginData.det*[key].Code`,
    // filled by the per-element `X-Action: Code` fetch). Dropping the code-less entries FIRST
    // deleted exactly those elements and `preserveCodeInSync` could no longer restore them, because
    // it only fills in codes of keys that still exist — so a single "Sync" wiped every element whose
    // code lived in the code rows, and `Update` then OVERWROTE the installation-wide documentation
    // with the pruned result. (The export path below already used this safe order.)
    this.preserveCodeInSync(localNodeData);

    // Deliberately NO `dropCodeLess` on the write path.
    //
    // It drops every entry whose `Code` is not INLINED in the JSON, which is NOT the same as "has no
    // code": the JavaScript of an element may live only in its `<detail>_<element>` code row and reach
    // `localNodeData` only through `preserveCodeInSync` (from the designer's live registry). Pruning
    // here therefore deleted real elements - and because `Update` overwrites the installation-wide
    // documentation, one Sync destroyed them for every installation sharing the database.
    //
    // Path segments are kept out of the LISTS instead, which is all the original report asked for:
    // `enrichData` below omits every entry with an empty `Description`, and the designer's
    // `LocalDocInterface` filters the stored listings the same way. Storing a harmless path segment is
    // cosmetic; deleting a real element is data loss. `onExport` may still prune - an export is a
    // copy, not the source of truth.
    //
    // Side effect: this also (re)applies the freshly stored entries to the live registry and the
    // element panel's option lists.
    this.enrichData(window[this.docPath], localNodeData);
    // #endregion Generate data to sync.
    const $ = getJQuery();

    this.synchronizing = true;
    // #region Sync
    const documentation = JSON.stringify({
      fslFunctionalities: window.CodbiPluginData.fslFunctionalities,
      detFunctionalities: localNodeData.detFunctionalities,
      fslElementplaceholder: window.CodbiPluginData.fslElementplaceholder,
      detElementplaceholder: localNodeData.detElementplaceholder,
      detStandards: localNodeData.detStandards,
      fileListing: window.CodbiPluginData.fileListing,
    });

    /**
     * Uploads the documentation to the plugin.
     *
     * The server refuses a TOTAL wipe (HTTP 409 `EMPTY_OVERWRITE`) when the incoming document carries
     * no element with a code body at all while the stored one still has elements - that is almost
     * always a lost client state or a failed read, not an intentional purge. The user is asked once
     * and the upload is repeated with `ForceEmpty=true` on confirmation.
     *
     * @param forceEmpty Override the server's wipe guard.
     */
    const uploadDocumentation = (forceEmpty = false): Promise<void> =>
      new Promise<void>((resolve) => {
        $.ajax({
          url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
          type: "POST",
          headers: {
            "X-Action": "Update",
          },
          data: forceEmpty ? { ToWrite: documentation, ForceEmpty: "true" } : { ToWrite: documentation },
          success: (response) => {
            this.synchronizing = false;
            this.synchronized = true;

            // Reflect the just-synced functionality types into the designer's LIVE registry so the element
            // config panel's applicability listing picks them up on its next render, instead of only after
            // a full designer reload (which is where the stored doc is merged into `detFunctionalities`).
            this.applyTypesToLiveRegistry(localNodeData.detFunctionalities);
            // ...and re-render the panel right away, so the change is visible on the spot rather than
            // after re-selecting the element. The hook is published by the per-element config editor.
            window.CodbiPluginData?.refreshElementConfig?.();

            this.cdr.markForCheck();
            resolve();
          },
          error: (xhr: unknown) => {
            const response = xhr as
              | { status?: number; responseJSON?: { reason?: string; storedElements?: number } }
              | undefined;
            const storedElements = response?.responseJSON?.storedElements ?? 0;

            if (response?.status === 409 && response.responseJSON?.reason === "EMPTY_OVERWRITE") {
              const proceed = confirm(
                `${this.translocoService.translate("RP.Tabs.Header.Functions.Sync.WipeGuard")}\n\n` +
                  `(${storedElements})`,
              );

              if (proceed) {
                void uploadDocumentation(true).then(resolve);

                return;
              }

              this.synchronizing = false;
              this.synchronized = false;

              this.cdr.markForCheck();
              alert(this.translocoService.translate("RP.Tabs.Header.Functions.Sync.WipeGuardAborted"));
              resolve();

              return;
            }

            this.synchronizing = false;

            this.cdr.markForCheck();

            alert(this.translocoService.translate("RP.Tabs.Header.Functions.Sync.NotAllowed"));
            resolve();
          },
        });
      });

    await uploadDocumentation();
    // #endregion Sync
    // #region Imported Code Upload.
    for (const key of this.importedCodeToUpload.keys()) {
      await this.importedCodeToUpload.get(key)();

      this.importedCodeToUpload.delete(key);
    }
    // #endregion Imported Code Upload.
    // #region Code Renaming
    for (const toDelete of this.renamedElements) {
      await getJQuery().ajax({
        url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
        type: "POST",
        headers: {
          "X-Action": "Rename Code",
          "X-ActionDetail": toDelete.type,
          "X-Element": toDelete.oldPath,
          "X-NewElement": toDelete.newPath,
        },
        data: {
          ToWrite: "",
        },
        success: (response) => {
          this.synchronizing = false;
          this.synchronized = true;

          this.cdr.markForCheck();
        },
      });
    }

    this.renamedElements = [];
    // #endregion Code Renaming
    // #region Code Deletion
    for (const toDelete of this.removedElements) {
      // A path that EXISTS in the documentation about to be stored must NOT be deleted: a local element
      // the Form Assistant committed after the user deleted it (or one that was deleted and re-created)
      // leaves a STALE entry in the queue, and flushing it blindly removed the freshly stored code row —
      // the reported "the change was applied but the element is unchanged / gone" right after a commit.
      if (this.isStillDocumented(localNodeData, toDelete)) {
        continue;
      }
      if (!this.renamedElements.some((candidate) => candidate.oldPath === toDelete.path)) {
        await getJQuery().ajax({
          url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
          type: "POST",
          headers: {
            "X-Action": "Update Code",
            "X-ActionDetail": toDelete.type,
            "X-Element": toDelete.path,
          },
          data: {
            ToWrite: "",
          },
          success: (response) => {
            this.synchronizing = false;
            this.synchronized = true;

            this.cdr.markForCheck();
          },
        });
      }
    }

    this.removedElements = [];
    // #endregion Code Deletion
  }
  // #endregion Synchronization
  // #region API-Doc Updates
  /**
   * Updates the API documentation for the specified {@link Manager.currentlySelectedTreeNode } **toUpdate**.
   *
   * @param toUpdate The {@link TreeNode } to update in the API documentation. */
  protected updateNodeToAPIDoc() {
    this.activeTabDocRef[this.currentlySelectedTreeNodePath] = this.convertSingleNode(
      this.currentlySelectedTreeNode,
      this.activeTab,
    );
    // #region Update FSL if necessary
    if (
      this.currentlySelectedTreeNode.data.Description !== "" &&
      this.activeTabDocFSL.indexOf(`"${this.currentlySelectedTreeNodePath.toLowerCase()}.js"`) === -1
    ) {
      this.activeTabDocFSL = `${this.activeTabDocFSL.substring(0, this.activeTabDocFSL.length - 1)},\"${this.currentlySelectedTreeNodePath.toLowerCase()}.js\"]`;
    }
    // #endregion Update FSL if necessary
    this.activeTabDocRef[this.currentlySelectedTreeNodePath].local = true;

    this.activeTabDocUpdater(this.activeTabDocFSL);

    this.synchronized = false;
  }
  // #endregion API-Doc Updates
  // #region Exporting
  // #region Schematics
  /** The ZOD-Schema of a {@link TreeNode } needed by this {@link Manager }.*/
  protected static zshTeeNode = z.lazy(() =>
    z.object({
      label: z.string().optional(),
      data: z.any().optional(),
      children: z.array(Manager.zshTeeNode).optional(),
      key: z.string().optional(),
    }),
  );
  // #endregion Schematics
  /**
   * Converts a list of {@link TreeNode }s into a structured object.
   *
   * @param toExtractFrom The list of {@link TreeNode }s to convert.
   * @param base          The base string to prepend to the keys of the resulting object (for recursion only).
   *
   * @returns The structured object containing the converted nodes. */
  convertNodes(toExtractFrom: TreeNode[], base: string | undefined = undefined): object {
    const result = {};
    // #region Conversion.
    for (const node of toExtractFrom) {
      // The allowed widget classes, written under the CANONICAL `supportedFormelementtypes` key the
      // designer reads. An empty selection becomes `undefined` (dropped by the JSON serialization) so
      // it never overrides a built-in functionality's applicability upstream — exactly like `Summary`.
      const formElementTypes = this.parseFormElementTypes(
        node.data?.supportedFormelementtypes ?? node.data?.formElements,
      );
      result[`${base ? `${base.toLowerCase()}.` : ""}${node.label.toLowerCase()}`] = {
        Description: node.data ? node.data.Description.replace(/'/g, "") : "",
        // The short description (per-language map); `undefined` when empty so it never overrides a
        // built-in summary upstream.
        Summary: this.normalizeSummary(node.data?.Summary),
        Parameter: node.data?.Parameter ? this.arrayToObject(node.data.Parameter) : [],
        globals: node.data?.globals ? this.arrayToObject(node.data.globals) : [],
        classes: node.data?.classes ? this.arrayToObject(node.data.classes) : [],
        // The allowed form-element types of a functionality (empty ⇒ "any element").
        supportedFormelementtypes: formElementTypes.length > 0 ? formElementTypes : undefined,
        notes: node.data.Notes ? node.data.Notes : "",
        CondensedPrompt: node.data?.CondensedPrompt ?? "",
        DetailedPrompt: node.data?.DetailedPrompt ?? "",
        ParameterPrompts: node.data ? this.arrayToPromptObject(node.data.Parameter) : {},
        GlobalPrompts: node.data ? this.arrayToPromptObject(node.data.globals) : {},
        ClassPrompts: node.data ? this.arrayToPromptObject(node.data.classes) : {},
      };

      if (node.children) {
        const extractedChildren = this.convertNodes(
          node.children,
          base === undefined ? node.label : `${base.toLowerCase()}.${node.label.toLowerCase()}`,
        );

        for (const child in extractedChildren) {
          result[child.toLowerCase()] = extractedChildren[child];
        }
      }
    }
    // #endregion Conversion.
    return result;
  }
  /**
   * Returns the topmost parent {@link TreeNode } with just the children leading to the one **toIsolate**.
   *
   * @param toIsolate The {@link TreeNode } to isolate.
   *
   * @returns The requested {@link TreeNode }. */
  protected isolateNode(toIsolate: TreeNode): TreeNode | undefined {
    const path: TreeNode[] = [];
    let currentNode: TreeNode | undefined = toIsolate;

    while (currentNode) {
      path.unshift(currentNode);
      currentNode = currentNode.parent;
    }

    if (path.length === 0) {
      return undefined;
    }

    let newRoot: TreeNode | undefined = undefined;
    let currentNewNode: TreeNode | undefined = undefined;

    for (let i = 0; i < path.length; i++) {
      const originalNode = path[i];
      const nextNodeInPath = path[i + 1];

      const newNode: TreeNode = {
        label: originalNode.label,
        key: originalNode.key,
        data: originalNode.data ? { ...originalNode.data } : undefined,
        children: nextNodeInPath ? [{} as TreeNode] : [],
        parent: undefined,
      };

      if (i === 0) {
        newRoot = newNode;
        currentNewNode = newNode;
      } else if (currentNewNode) {
        currentNewNode.children[0] = newNode;
        newNode.parent = currentNewNode;
        currentNewNode = newNode;
      }
    }

    if (currentNewNode) {
      currentNewNode.children = path[path.length - 1].children.map((child) => child);
    }

    return newRoot;
  }
  /**
   * Exports the {@link Manager.currentlySelectedTreeNode } into a JSON file.
   *
   * @param event The {@link Event } received. */
  protected onExportNode(event: Event) {
    // #region Update the currently selected node to be the one corresponding to the clicked remove button.
    INSTANCE.tsCheck<HTMLElement>(
      event.target,
      HTMLElement,
    ).parentElement.parentElement.parentElement.parentElement.parentElement.click();
    // #endregion Update the currently selected node to be the one corresponding to the clicked remove button.
    // #region Conversion
    const toExport: {
      detFunctionalities: object;
      detElementplaceholder: object;
      detStandards: object;
      fileListing: string;
      fslFunctionalities: string;
      fslElementplaceholder: string;
    } = {
      detFunctionalities: {},
      detElementplaceholder: {},
      detStandards: {},
      fileListing: "[]",
      fslFunctionalities: "[]",
      fslElementplaceholder: "[]",
    };

    const toConvert = this.currentlySelectedTreeNode;
    const parentBase = this.getTreeNodeBase(toConvert) || undefined;

    switch (this.activeTab) {
      case "Functionality":
        toExport.detFunctionalities = this.convertNodes([toConvert], parentBase);

        for (const key in toExport.detFunctionalities) {
          toExport.detFunctionalities[key].Code = window.CodbiPluginData.detFunctionalities[key]?.Code;
        }
        // #region Build file-listing
        {
          const fsl = new Array<string>();

          for (const key in toExport.detFunctionalities) {
            if (toExport.detFunctionalities[key].Description !== "") {
              fsl.push(`${key}.js`);
            }
          }

          toExport.fslFunctionalities = fsl.length === 0 ? "[]" : JSON.stringify(fsl);
        }
        // #endregion Build file-listing
        break;

      case "Elementplaceholder":
        toExport.detElementplaceholder = this.convertNodes([toConvert], parentBase);

        for (const key in toExport.detElementplaceholder) {
          toExport.detElementplaceholder[key].Code = window.CodbiPluginData.detElementplaceholder[key]?.Code;
        }
        // #region Build file-listing
        {
          const fsl = new Array<string>();

          for (const key in toExport.detElementplaceholder) {
            if (toExport.detElementplaceholder[key].Description !== "") {
              fsl.push(`${key}.js`);
            }
          }

          toExport.fslElementplaceholder = fsl.length === 0 ? "[]" : JSON.stringify(fsl);
        }
        // #endregion Build file-listing
        break;

      case "Standard":
        toExport.detStandards = this.convertNodes([toConvert], parentBase);

        for (const key in toExport.detStandards) {
          toExport.detStandards[key].Code = window.CodbiPluginData.detStandards[key]?.Code;
        }
        // #region Build file-listing
        {
          const fsl = new Array<string>();

          for (const key in toExport.detStandards) {
            if (toExport.detStandards[key].Description !== "") {
              fsl.push(`${key}.js`);
            }
          }

          toExport.fileListing = fsl.length === 0 ? "[]" : JSON.stringify(fsl);
        }
        // #endregion Build file-listing
        break;
    }
    // #endregion Conversion
    // #region Save to file
    const blob = new Blob([JSON.stringify(toExport)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");

    a.href = url;
    a.download = `CodBi / Local API-Documentation / ${this.activeTab} / ${toConvert.label}.json`;

    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);

    URL.revokeObjectURL(url);
    // #endregion Save to file
  }
  // #endregion Exporting
  // #region Internationalization
  @Input() protected language: string = "de";
  // #endregion Internationalization
  // #region Basics
  @ViewChild("CodBi_LocalAPIDoc_New_Panel_Close") protected CodBi_LocalAPIDoc_New_Panel_Close!: ElementRef;
  /** Stores the currently unfolded segments of the right panel's accordion. */
  protected activeAccordion: string[] = ["Description"];
  // #region Data Management
  /** Stores the {@link TreeNode }-Representation of the local API-Doc Functionalities. */
  protected items: TreeNode[] = [];
  /** Stores the {@link TreeNode }-Representation of the local API-Doc Elementplaceholder. */
  protected itemsElementplaceholder = [];
  /** Stores the {@link TreeNode }-Representation of the local API-Doc Standard Configurations. */
  protected itemsStandard = [];
  /**
   * Retrieves either {@link Manager.items }, {@link Manager.itemsElementplaceholder }, {@link Manager.itemsStandards } depending on {@link this.activeTab }.
   *
   * @returns The currently active tab's {@link TreeNode } list. */
  protected get currentItems(): TreeNode[] {
    return this.activeTab === "Functionality"
      ? this.items
      : this.activeTab === "Elementplaceholder"
        ? this.itemsElementplaceholder
        : this.itemsStandard;
  }
  /** Stores the last selected {@link TreeNode } per tab so it can be restored on tab switch. */
  protected lastSelectedNodePerTab: Record<string, TreeNode | undefined> = {};
  /** Stores the currently selected {@link TreeNode }. */
  protected _currentlySelectedTreeNode: TreeNode;
  /**
   * Gets the {@link Manager._currentlySelectedTreeNode }.
   *
   * @returns The {@link Manager._currentlySelectedTreeNode }. */
  protected get currentlySelectedTreeNode(): TreeNode {
    return this._currentlySelectedTreeNode;
  }
  /**
   * Sets the {@link Manager._currentlySelectedTreeNode } which can't be set to **NULL**.
   *
   * @params toSet The {@link Manager._currentlySelectedTreeNode } to set as the current one. */
  protected set currentlySelectedTreeNode(toSet: TreeNode) {
    if (toSet === null) {
      return;
    }

    this._currentlySelectedTreeNode = toSet;
    this.lastSelectedNodePerTab[this._activeTab] = toSet;
  }
  /**
   * Sets the local API-Documentation as a JSON-{@link String } which will be parsed, stored in
   * {@link Manager.parsedAPIDoc } and joined with the {@link window.CodbiPluginData } marking the local entries by
   * setting a **local** property to **TRUE** on them.
   * The {@link Manager.items }, {@link Manager.itemsElementplaceholder } and {@link Manager.itemsStandard } will be
   * set accordingly to the parsed data. */
  @Input("apidoc")
  protected set apidoc(toSet: string) {
    this.parsedAPIDoc = JSON.parse(toSet);
    // #region Set items
    this.items = this.toTreeNodes(this.parsedAPIDoc.detFunctionalities);
    this.itemsElementplaceholder = this.toTreeNodes(this.parsedAPIDoc.detElementplaceholder);
    this.itemsStandard = this.toTreeNodes(this.parsedAPIDoc.detStandards);
    // #endregion Set items
    this.mergeDocIntoLiveRegistry();
  }
  /**
   * Merges the stored documentation into the designer's LIVE registry
   * (`window.CodbiPluginData.det*`) and flags the entries as `local`.
   *
   * Entries the live registry does not know yet — typically a local element just committed by the Form
   * Assistant — are ADDED, so the element config panel and the on-canvas markers can use them without a
   * designer reload. The stored doc does not carry the build-time metadata, so `parameters`,
   * `supportedFormelementtypes` and `Summary` of an already known entry are kept (see
   * `applyTypesToLiveRegistry` and `LocalDocInterface`).
   */
  private mergeDocIntoLiveRegistry(): void {
    const doc = this.parsedAPIDoc;

    if (doc === undefined || window.CodbiPluginData === undefined) {
      return;
    }
    type Registry = Record<string, Record<string, unknown>>;
    const merge = (stored: Registry | undefined, registry: Registry | undefined): void => {
      if (!stored || !registry) {
        return;
      }
      for (const key of Object.keys(stored)) {
        const entry = stored[key];
        const live = registry[key];

        if (live === undefined) {
          registry[key] = { ...entry, local: true };
          continue;
        }
        registry[key] = {
          ...live,
          ...entry,
          parameters: entry["parameters"] ?? live["parameters"],
          supportedFormelementtypes: entry["supportedFormelementtypes"] ?? live["supportedFormelementtypes"],
          Summary: entry["Summary"] ?? live["Summary"],
          local: true,
        };
      }
    };
    const data = window.CodbiPluginData as unknown as {
      detFunctionalities?: Registry;
      detElementplaceholder?: Registry;
      detStandards?: Registry;
    };
    const stored = doc as unknown as {
      detFunctionalities?: Registry;
      detElementplaceholder?: Registry;
      detStandards?: Registry;
    };

    merge(stored.detFunctionalities, data.detFunctionalities);
    merge(stored.detElementplaceholder, data.detElementplaceholder);
    merge(stored.detStandards, data.detStandards);
  }
  /**
   * Reloads the local API-doc from the plugin and rebuilds every tree.
   *
   * The manager is created ONCE per designer page from a snapshot (`apidoc` input), so a change made
   * outside the manager — e.g. a local element committed by the Form Assistant — stayed invisible until
   * the designer was reloaded. This re-fetches the stored documentation and re-applies it, which also
   * feeds the newly stored entries into the live registry (so the config panel and the markers see them
   * immediately).
   */
  public reloadLocalApiDoc(): void {
    getJQuery().ajax({
      url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
      type: "GET",
      headers: {
        "X-Action": "Retrieve",
      },
      success: (response: unknown) => {
        try {
          this.apidoc = JSON.stringify(response);
          if (this.items && this.items.length > 0) {
            this.currentlySelectedTreeNode = this.items[0];
          }
          // The panel lists and the marker badges read the SAME registry and must reflect the change.
          window.CodbiPluginData?.refreshElementConfig?.();
          this.cdr.markForCheck();
        } catch (x) {
          console.warn("[CodBi] Could not reload the local API-doc", x);
        }
      },
    });
  }
  /** Stores the parsed {@link Manager.apidoc }. */
  protected parsedAPIDoc: ImportedApiDoc | undefined;
  /** Stores the Path to CodBi's internal API Doc. */
  protected _docPath: string | undefined;
  /**
   * Sets the {@link Manager._docPath }.
   *
   * @params toSet The path to CodBi's internal API DOC. */
  @Input("docpath")
  protected set docPath(toSet: string) {
    this._docPath = toSet;
  }
  /**
   * Gets the {@link Manager._docPath }.
   *
   * @returns The {@link Manager._docPath }. */
  protected get docPath(): string {
    return this._docPath;
  }
  /** Stores the currently selected  {@link TreeNode }'s {@link TreeNode.data }. */
  protected _currentNodeData: TreeNodeData | undefined;
  /**
   * Gets the {@link Management._currentNodeData }.
   *
   * @returns The {@link Management._currentNodeData }. */
  get currentlySelectedFunctionalityData(): TreeNodeData {
    return this._currentNodeData;
  }
  /**
   * Gets the {@link Manager._currentNodeData }'s **Description** property.
   *
   * @returns The {@link _currentNodeData }'s **Description**.
   */
  get description(): string {
    return this._currentNodeData ? this._currentNodeData.Description : "N/A";
  }
  /**
   * Sets the {@link Manager._currentNodeData }'s **Description**. Setting this property to **UNDEFINED** will result
   * in setting it to an empty {@link string }.
   *
   * @param toSet The {@link Manager._currentNodeData }'s **Description**. */
  set description(toSet: string) {
    if (this._currentNodeData === undefined) {
      return;
    }
    if (this._currentNodeData.Description === undefined) {
      this._currentNodeData.Description = "";
    }

    this._currentNodeData.Description = toSet;
  }
  /**
   * Gets the {@link Manager._currentNodeData }'s **CondensedPrompt** property.
   *
   * @returns The {@link _currentNodeData }'s **CondensedPrompt** (the compact prompt transmitted to
   * the AI), or an empty {@link string } if not set. */
  get condensedPrompt(): string {
    return this._currentNodeData ? (this._currentNodeData.CondensedPrompt ?? "") : "";
  }
  /**
   * Sets the {@link Manager._currentNodeData }'s **CondensedPrompt** property and marks this
   * {@link Manager } as not synchronized.
   *
   * @param toSet The {@link Manager._currentNodeData }'s **CondensedPrompt**. */
  set condensedPrompt(toSet: string) {
    if (this._currentNodeData === undefined) {
      return;
    }

    this._currentNodeData.CondensedPrompt = toSet;
    this.synchronized = false;
  }
  /**
   * Gets the {@link Manager._currentNodeData }'s **DetailedPrompt** property.
   *
   * @returns The {@link _currentNodeData }'s **DetailedPrompt** (the element's own detailed prompt),
   * or an empty {@link string } if not set. */
  get detailedPrompt(): string {
    return this._currentNodeData ? (this._currentNodeData.DetailedPrompt ?? "") : "";
  }
  /**
   * Sets the {@link Manager._currentNodeData }'s **DetailedPrompt** property and marks this
   * {@link Manager } as not synchronized.
   *
   * @param toSet The {@link Manager._currentNodeData }'s **DetailedPrompt**. */
  set detailedPrompt(toSet: string) {
    if (this._currentNodeData === undefined) {
      return;
    }

    this._currentNodeData.DetailedPrompt = toSet;
    this.synchronized = false;
  }
  // #endregion Data Management
  // #region Resources
  /** Stores the **URL** to resources. */
  @Input() resourceurl: string | undefined;
  // #endregion Resources
  // #region Internationalization
  /**
   * Invokes {@link i18n } with the specified **key**.
   *
   * @param key See {@link i18n }.
   *
   * @returns See {@liuk i18n }.
   */
  protected i18n(key: TMessageKey): string {
    return i18n(key);
  }
  // #endregion Internationalization
  // #region Tree View
  /** Stores an {@link ElementRef } to the left panel's **p-treeview**. */
  @ViewChild("CodBi_LocalAPIDoc_Tree", { read: ElementRef }) protected CodBi_LocalAPIDoc_Tree!: ElementRef;
  /** Stores an {@link ElementRef } to the left panel's **p-treeview**. */
  @ViewChild("CodBi_LocalAPIDoc_Tree") protected CodBi_LocalAPIDoc_Tree_Component!: Tree;
  // #region Watermark
  /** Stores the URL to the watermark to use as the {@link Manager.CodBi_LocalAPIDoc_Tree }'s CSS-Background-Image. */
  @Input() protected watermark: string = "";
  // #endregion Watermark
  /** Stores the currently selected {@link TreeNode }. */
  protected _currentNode: TreeNode;
  /**
   * Sets {@link Manager._currentNode } and {@link Manager._currentNodeData }.
   *
   * @param event The {@link TreeNodeSelectEvent }. */
  protected onNodeSelect(event: TreeNodeSelectEvent) {
    this._currentNode = event.node;
    this._currentNodeData = event.node.data;
  }
  /**
   * Determines whether the given {@link TreeNode } represents an AI-capable CodBi element, i.e. one
   * that has a condensed prompt, a detailed prompt **and** code. Only such elements are written to
   * the AI prompt tables and are transmitted to the AI.
   *
   * @param node The {@link TreeNode } to check.
   * @returns **True** if the element is AI-capable, otherwise **false**. */
  protected isAiCapable(node: TreeNode): boolean {
    const data = node?.data as TreeNodeData | undefined;
    if (!data) {
      return false;
    }

    const condensed = (data.CondensedPrompt ?? "").trim();
    const detailed = (data.DetailedPrompt ?? "").trim();
    if (condensed.length === 0 || detailed.length === 0) {
      return false;
    }

    const ref = this.activeTabDocRef as Record<string, { Code?: string } | undefined>;
    const entry = ref[this.getFullNodePath(node)];
    const code = entry?.Code?.trim() ?? "";

    return code.length > 0;
  }
  // #region Management
  /** Stores an {@link ElementRef } to a {@link HTMLInputElement } used to rename a {@link TreeNode }. */
  @ViewChild("CodBi_LocalAPIDoc_Tree_Rename_Input") CodBi_LocalAPIDoc_Tree_Rename_Input!: ElementRef;
  // #endregion Management
  // #endregion Tree View
  /** Closes the {@link Manager.CodBi_LocalAPIDoc } panel by adding the `--closed` class to it. */
  protected onClick_CodBi_LocalAPIDoc_RightPanel_Options_ClosePanel() {
    window.CodbiPluginData.managerClosed();
  }
  /** Whether the {@link Manager.CodBi_LocalAPIDoc } panel is currently maximized (fullscreen). */
  protected maximized: boolean = false;
  /** Maximizes/restores the {@link Manager.CodBi_LocalAPIDoc } panel by toggling the host container's fullscreen state. */
  protected onClick_CodBi_LocalAPIDoc_RightPanel_Options_Maximize() {
    const host = document.getElementById("cCodBi_LocalAPIDoc");
    this.maximized = !this.maximized;
    if (host) {
      host.classList.toggle("--maximized", this.maximized);
      // Belt-and-suspenders: apply the geometry inline as well, so the resize works even if
      // the stylesheet rule is not (yet) loaded.
      if (this.maximized) {
        host.style.left = "0vw";
        host.style.top = "0vh";
        host.style.width = "100vw";
        host.style.height = "100vh";
        host.style.borderRadius = "0";
      } else {
        host.style.left = "";
        host.style.top = "";
        host.style.width = "";
        host.style.height = "";
        host.style.borderRadius = "";
      }
    }
    // NOTE: Do NOT call window.CodbiPluginData.managerMaximize() here — the designer bridge
    // toggles the same "--maximized" class, which would cancel this toggle (maximize would
    // immediately restore and restore would re-maximize).
  }
  /** The {@link ChangeDetectorRef } for this {@link Manager }.*/
  protected cdr: ChangeDetectorRef;
  /** The {@link TranslocoService } used by this {@link Manager }. */
  public translocoService: TranslocoService;
  // #region Initialization
  /**
   * Constructs this {@link Manager } by registering **ALT + C** as the hotkey for showing/hiding itself and
   * setting the {@link Manager.cdr } as also the {@link Manager.translocoService }.
   *
   * @param cdr               The {@link Manager.cdr }.
   * @param translocoService  The {@link Manager.translocoService }. */
  constructor(cdr: ChangeDetectorRef, translocoService: TranslocoService) {
    this.cdr = cdr;
    this.translocoService = translocoService;
    // #region Register Translation Service
    window.CodbiPluginData.retrieveManagerTranslatedResource = (id: string): string => {
      return this.translocoService.translate(id);
    };
    // #endregion Register Translation Service
    // #region Hotkey Registration
    document.addEventListener("keyup", (event) => {
      if (event.altKey && event.key === "c") {
        if (this.CodBi_LocalAPIDoc.nativeElement.classList.contains("--closed")) {
          this.CodBi_LocalAPIDoc.nativeElement.classList.remove("--closed");
          this.CodBi_LocalAPIDoc.nativeElement.classList.add("--opened");
        } else {
          this.CodBi_LocalAPIDoc.nativeElement.classList.remove("--opened");
          this.CodBi_LocalAPIDoc.nativeElement.classList.add("--closed");
        }
      }
    });
    // #endregion Hotkey Registration
    // #region Restore activity bar when coming out of responsive shrinked view.
    window.matchMedia("screen and (min-width: 110em)").addEventListener("change", (event) => {
      if (event.matches) {
        const activeTab = document.querySelector(`#CodBi_LocalAPIDoc p-tab[ value = "${this.activeTab}"]`);
        const boundariesCurrentTab = activeTab.getBoundingClientRect();

        document
          .querySelector("#CodBi_LocalAPIDoc .p-tablist-active-bar")
          .setAttribute(
            "style",
            `width: ${boundariesCurrentTab.width}px ; left: ${boundariesCurrentTab.x - activeTab.parentElement.getBoundingClientRect().left}px ;`,
          );
      }
    });
    // #endregion Restore activity bar when coming out of responsive shrinked view.
  }
  /** Initiates this {@link Manager } further by setting the {@link Manager.translocoService }'s active language
   *  to {@link Manager.language }. */
  /** Rebuilds the trees when another component changed the stored documentation. */
  private readonly onLocalDocChanged = (): void => this.reloadLocalApiDoc();
  ngOnInit() {
    this.translocoService.setActiveLang(this.language);
  }
  // #region Imported Code Upload
  /** Stores the uploads to perform to upload imported code. */
  protected importedCodeToUpload: Map<{ type: string; key: string }, () => Promise<void>> = new Map<
    { type: string; key: string },
    () => Promise<void>
  >();
  // #endregion Imported Code Upload
  /**
   * Initializes the view further by setting the watermark, registering the close dialog and the import
   * file selection handler. */
  ngAfterViewInit() {
    // Fetch the installed FORMCYCLE widget classes (core + plugins) once, so the functionality's
    // "Form element types" listing can offer every type (see `fetchInstalledFormElementTypes`).
    this.fetchInstalledFormElementTypes();
    // Something OUTSIDE the manager (the Form Assistant) committed a local element: rebuild the trees
    // so the new element is visible immediately instead of only after a designer reload.
    window.addEventListener("codbi-local-doc-changed", this.onLocalDocChanged);
    getJQuery().ajax({
      url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
      type: "GET",
      headers: {
        "X-Action": "Sync Allowed",
      },
      success: (response) => {
        this.syncAllowed = response.message !== "FALSE";
      },
      error: () => {
        this.syncAllowed = false;
      },
    });
    // #region Apply Watermark
    this.CodBi_LocalAPIDoc_Tree.nativeElement.style.backgroundImage = `url('${this.watermark}')`;
    // #endregion Apply Watermark
    // #region Preselect first node, if available.
    if (this.items && this.items.length > 0) {
      this.currentlySelectedTreeNode = this.items[0];
      this._currentNodeData = this.currentlySelectedTreeNode.data;
    }
    // #endregion Preselect first node, if available.
    // #region Register close dialog handler.
    this.CodBi_LocalAPIDoc_New_Panel_Close.nativeElement.addEventListener("click", (event) => {
      this.CodBi_LocalAPIDoc_New.nativeElement.style.display = "none";
      (this.CodBi_LocalAPIDoc.nativeElement as HTMLElement).classList.remove("-submerged");
    });
    // #endregion Register close dialog handler.
    // #region Register file to import selected handler.
    this.CodBi_LocalAPIDoc_RightPanel_Options_Import_Dialogue.nativeElement.addEventListener("change", (event) => {
      const file = (event.target as HTMLInputElement).files?.[0];

      this.synchronizing = true;

      if (file) {
        const reader = new FileReader();
        reader.onload = (e) => {
          try {
            const fileContent = e.target?.result as string;
            const parsedData: APIDocJSON = JSON.parse(fileContent);
            // #region Rename items that're already existent.
            const functionalityKeysAlreadyExistent = new Array<string>();
            const importSuffix = this.translocoService.translate("RP.Tabs.Header.Functions.Import.Elementsuffix");

            for (const candidate of Object.keys(parsedData.detFunctionalities)) {
              if (
                parsedData.detFunctionalities[candidate].Description === "" ||
                window.CodbiPluginData.detFunctionalities[candidate]
              ) {
                if (parsedData.detFunctionalities[candidate].Description !== "") {
                  let renamedFuncKey = `${candidate}${importSuffix}`;
                  let importCounter = 1;
                  while (window.CodbiPluginData.detFunctionalities[renamedFuncKey]) {
                    renamedFuncKey = `${candidate}${importSuffix}_${importCounter++}`;
                  }
                  parsedData.detFunctionalities[renamedFuncKey] = parsedData.detFunctionalities[candidate];
                  parsedData.fslFunctionalities = parsedData.fslFunctionalities.replace(
                    `${candidate}.js`,
                    `${renamedFuncKey}.js`,
                  );
                  if (parsedData.detFunctionalities[renamedFuncKey]?.Code) {
                    const escapedCandidate = candidate.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
                    parsedData.detFunctionalities[renamedFuncKey].Code = parsedData.detFunctionalities[
                      renamedFuncKey
                    ].Code.replace(new RegExp(`"${escapedCandidate}"`, "gi"), `"${renamedFuncKey}"`).replace(
                      new RegExp(`'${escapedCandidate}'`, "gi"),
                      `'${renamedFuncKey}'`,
                    );
                  }
                }

                delete parsedData.detFunctionalities[candidate];

                functionalityKeysAlreadyExistent.push(candidate);
              }
            }

            const standardsKeysAlreadyExistent = new Array<string>();

            for (const candidate of Object.keys(parsedData.detStandards)) {
              if (
                parsedData.detStandards[candidate].Description === "" ||
                window.CodbiPluginData.detStandards[candidate]
              ) {
                if (parsedData.detStandards[candidate].Description !== "") {
                  let renamedStdKey = `${candidate}${importSuffix}`;
                  let importCounter = 1;
                  while (window.CodbiPluginData.detStandards[renamedStdKey]) {
                    renamedStdKey = `${candidate}${importSuffix}_${importCounter++}`;
                  }
                  parsedData.detStandards[renamedStdKey] = parsedData.detStandards[candidate];

                  parsedData.fileListing = parsedData.fileListing.replace(`${candidate}.js`, `${renamedStdKey}.js`);
                  if (parsedData.detStandards[renamedStdKey]?.Code) {
                    const escapedCandidate = candidate.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
                    parsedData.detStandards[renamedStdKey].Code = parsedData.detStandards[renamedStdKey].Code.replace(
                      new RegExp(`"${escapedCandidate}"`, "gi"),
                      `"${renamedStdKey}"`,
                    ).replace(new RegExp(`'${escapedCandidate}'`, "gi"), `'${renamedStdKey}'`);
                  }
                }

                delete parsedData.detStandards[candidate];

                standardsKeysAlreadyExistent.push(candidate);
              }
            }

            const epKeysAlreadyExistent = new Array<string>();

            for (const candidate of Object.keys(parsedData.detElementplaceholder)) {
              if (
                parsedData.detElementplaceholder[candidate].Description === "" ||
                window.CodbiPluginData.detElementplaceholder[candidate]
              ) {
                if (parsedData.detElementplaceholder[candidate].Description !== "") {
                  let renamedEpKey = `${candidate}${importSuffix}`;
                  let importCounter = 1;
                  while (window.CodbiPluginData.detElementplaceholder[renamedEpKey]) {
                    renamedEpKey = `${candidate}${importSuffix}_${importCounter++}`;
                  }
                  parsedData.detElementplaceholder[renamedEpKey] = parsedData.detElementplaceholder[candidate];

                  parsedData.fslElementplaceholder = parsedData.fslElementplaceholder.replace(
                    `${candidate}.js`,
                    `${renamedEpKey}.js`,
                  );
                  if (parsedData.detElementplaceholder[renamedEpKey]?.Code) {
                    const escapedCandidate = candidate.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
                    parsedData.detElementplaceholder[renamedEpKey].Code = parsedData.detElementplaceholder[
                      renamedEpKey
                    ].Code.replace(new RegExp(`"${escapedCandidate}"`, "gi"), `"${renamedEpKey}"`).replace(
                      new RegExp(`'${escapedCandidate}'`, "gi"),
                      `'${renamedEpKey}'`,
                    );
                  }
                }

                delete parsedData.detElementplaceholder[candidate];

                epKeysAlreadyExistent.push(candidate);
              }
            }
            // #endregion Rename items that're already existent.
            // #region Upload Code
            for (const key in parsedData.detFunctionalities) {
              if (window.CodbiPluginData.detFunctionalities[key]) {
                continue;
              }

              if (parsedData.detFunctionalities[key].Code) {
                this.importedCodeToUpload.set({ type: "Functionality", key: key }, () => {
                  return new Promise<void>((resolve, reject) => {
                    getJQuery().ajax({
                      url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
                      type: "POST",
                      headers: {
                        "X-Action": "Update Code",
                        "X-ActionDetail": "Functionality",
                        "X-Element": key,
                      },
                      data: {
                        ToWrite: parsedData.detFunctionalities[key].Code,
                      },
                      success: (response) => {
                        if (window.CodbiPluginData.detFunctionalities[key]) {
                          window.CodbiPluginData.detFunctionalities[key].Code = parsedData.detFunctionalities[key].Code;
                        }

                        this.cdr.markForCheck();
                        resolve();
                      },
                    });
                  });
                });
              }
            }

            for (const key in parsedData.detElementplaceholder) {
              if (parsedData.detElementplaceholder[key].Code) {
                this.importedCodeToUpload.set({ type: "Elementplaceholder", key: key }, () => {
                  return new Promise<void>((resolve, reject) => {
                    getJQuery().ajax({
                      url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
                      type: "POST",
                      headers: {
                        "X-Action": "Update Code",
                        "X-ActionDetail": "Elementplaceholder",
                        "X-Element": key,
                      },
                      data: {
                        ToWrite: parsedData.detElementplaceholder[key].Code,
                      },
                      success: (response) => {
                        if (window.CodbiPluginData.detElementplaceholder[key]) {
                          window.CodbiPluginData.detElementplaceholder[key].Code =
                            parsedData.detElementplaceholder[key].Code;
                        }

                        this.cdr.markForCheck();
                        resolve();
                      },
                    });
                  });
                });
              }
            }

            for (const key in parsedData.detStandards) {
              if (parsedData.detStandards[key].Code) {
                this.importedCodeToUpload.set({ type: "Standard", key: key }, () => {
                  return new Promise<void>((resolve, reject) => {
                    getJQuery().ajax({
                      url: `${this.baseurl}plugin?name=CodBi_LocalAPIDoc`,
                      type: "POST",
                      headers: {
                        "X-Action": "Update Code",
                        "X-ActionDetail": "Standard",
                        "X-Element": key,
                      },
                      data: {
                        ToWrite: parsedData.detStandards[key].Code,
                      },
                      success: (response) => {
                        if (window.CodbiPluginData.detStandards[key]) {
                          window.CodbiPluginData.detStandards[key].Code = parsedData.detStandards[key].Code;
                        }

                        this.cdr.markForCheck();

                        resolve();
                      },
                    });
                  });
                });
              }
            }
            // #endregion Upload Code
            // #region Cancel pending deletions for re-imported elements.
            this.removedElements = this.removedElements.filter((removed) => {
              if (removed.type === "Functionality" && parsedData.detFunctionalities[removed.path]) {
                return false;
              }
              if (removed.type === "Elementplaceholder" && parsedData.detElementplaceholder?.[removed.path]) {
                return false;
              }
              if (removed.type === "Standard" && parsedData.detStandards?.[removed.path]) {
                return false;
              }
              return true;
            });
            // #endregion Cancel pending deletions for re-imported elements.
            // #region Snapshot pre-existing node paths.
            const collectNodePaths = (nodes: TreeNode[], prefix: string = ""): Set<string> => {
              const paths = new Set<string>();

              for (const node of nodes) {
                const fullPath = prefix ? `${prefix}.${node.label}` : node.label;

                paths.add(fullPath);

                if (node.children) {
                  for (const childPath of collectNodePaths(node.children, fullPath)) {
                    paths.add(childPath);
                  }
                }
              }

              return paths;
            };

            const preExistingFunctionalities = collectNodePaths(this.items);
            const preExistingEPs = collectNodePaths(this.itemsElementplaceholder);
            const preExistingStandards = collectNodePaths(this.itemsStandard);
            // #endregion Snapshot pre-existing node paths.
            const convertedData = this.mergeDataIntoStructuredTree(parsedData, {
              detElementplaceholder: this.itemsElementplaceholder,
              detFunctionalities: this.items,
              detStandards: this.itemsStandard,
            });

            this.linkParentsOfNodes(convertedData.detElementplaceholder);
            this.linkParentsOfNodes(convertedData.detFunctionalities);
            this.linkParentsOfNodes(convertedData.detStandards);
            this.generateTreeKeysOfNodes(convertedData.detElementplaceholder);
            this.generateTreeKeysOfNodes(convertedData.detFunctionalities);
            this.generateTreeKeysOfNodes(convertedData.detStandards);
            // #region Mark imported nodes and auto-expand their parents.
            const markAndExpandImported = (
              dataSection: { [key: string]: InputDataItem } | undefined,
              treeArray: TreeNode[] | undefined,
              preExisting: Set<string>,
            ) => {
              if (!dataSection || !treeArray) {
                return;
              }

              for (const key of Object.keys(dataSection)) {
                if (preExisting.has(key)) {
                  continue;
                }

                const node = this.findNodeInTree(treeArray, key.split("."));

                if (node) {
                  if (!node.data) {
                    node.data = { Description: "" } as TreeNodeData;
                  }

                  node.data.Imported = true;

                  if (node.parent) {
                    this.setStateToTopmost(true, node.parent);
                  }
                }
              }
            };

            markAndExpandImported(
              parsedData.detFunctionalities,
              convertedData.detFunctionalities,
              preExistingFunctionalities,
            );
            markAndExpandImported(
              parsedData.detElementplaceholder,
              convertedData.detElementplaceholder,
              preExistingEPs,
            );
            markAndExpandImported(parsedData.detStandards, convertedData.detStandards, preExistingStandards);
            // #endregion Mark imported nodes and auto-expand their parents.
            // #region Auto-switch to the tab containing the first imported node.
            if (parsedData.detFunctionalities && Object.keys(parsedData.detFunctionalities).length > 0) {
              this._activeTab = "Functionality";
            } else if (parsedData.detElementplaceholder && Object.keys(parsedData.detElementplaceholder).length > 0) {
              this._activeTab = "Elementplaceholder";
            } else if (parsedData.detStandards && Object.keys(parsedData.detStandards).length > 0) {
              this._activeTab = "Standard";
            }
            // #endregion Auto-switch to the tab containing the first imported node.
            // #region Remove not imported elements from filelistings.
            for (const toRemove of functionalityKeysAlreadyExistent) {
              convertedData.fslFunctionalities = convertedData.fslFunctionalities.filter(
                (candidate) => candidate !== `${toRemove}.js`,
              );
            }

            for (const toRemove of epKeysAlreadyExistent) {
              convertedData.fslElementplaceholder = convertedData.fslElementplaceholder.filter(
                (candidate) => candidate !== `${toRemove}.js`,
              );
            }

            for (const toRemove of standardsKeysAlreadyExistent) {
              convertedData.fileListing = convertedData.fileListing.filter(
                (candidate) => candidate !== `${toRemove}.js`,
              );
            }
            // #endregion Remove not imported elements from filelistings.
            this.itemsStandard = convertedData.detStandards;
            this.items = convertedData.detFunctionalities;
            this.itemsElementplaceholder = convertedData.detElementplaceholder;
            // #region Merge filelistings
            window.CodbiPluginData.fileListing = JSON.stringify([
              ...new Set([
                ...(JSON.parse(window.CodbiPluginData.fileListing) as string[]),
                ...convertedData.fileListing,
              ]),
            ]);

            window.CodbiPluginData.fslElementplaceholder = JSON.stringify([
              ...new Set([
                ...(JSON.parse(window.CodbiPluginData.fslElementplaceholder) as string[]),
                ...convertedData.fslElementplaceholder,
              ]),
            ]);
            window.CodbiPluginData.fslFunctionalities = JSON.stringify([
              ...new Set([
                ...(JSON.parse(window.CodbiPluginData.fslFunctionalities) as string[]),
                ...convertedData.fslFunctionalities,
              ]),
            ]);
            // #endregion Merge filelistings
            // #region Merge API-Doc entries.
            for (const key in parsedData.detFunctionalities) {
              // A local functionality is only applicable to a form element if it REALLY carries a code
              // body. Parent / container nodes (e.g. the `Lokaler` of `Lokaler.Rechner`) are pure path
              // segments without code and must not enter the live registry.
              const importedCode = parsedData.detFunctionalities[key]?.Code;
              if (typeof importedCode !== "string" || importedCode.trim() === "") {
                continue;
              }
              if (window.CodbiPluginData.detFunctionalities[key] === undefined) {
                // The allowed widget classes, under the CANONICAL key the designer's applicability
                // checks read (the legacy `formElements` alias of an older sync is still honored).
                const localTypes = this.parseFormElementTypes(
                  parsedData.detFunctionalities[key].supportedFormelementtypes ??
                    parsedData.detFunctionalities[key].formElements,
                );
                window.CodbiPluginData.detFunctionalities[key] = {
                  Description: parsedData.detFunctionalities[key].Description,
                  Summary: this.normalizeSummary(parsedData.detFunctionalities[key].Summary),
                  Parameter: parsedData.detFunctionalities[key].Parameter as { [name: string]: string },
                  // An empty/absent list ⇒ `undefined`, i.e. "any element".
                  supportedFormelementtypes: localTypes.length > 0 ? localTypes : undefined,
                  Code: parsedData.detFunctionalities[key].Code,
                  local: true,
                };
              }
            }

            for (const key in parsedData.detElementplaceholder) {
              if (window.CodbiPluginData.detElementplaceholder[key] === undefined) {
                window.CodbiPluginData.detElementplaceholder[key] = {
                  Description: parsedData.detElementplaceholder[key].Description,
                  Parameter: parsedData.detElementplaceholder[key].Parameter as { [name: string]: string },
                  Code: parsedData.detElementplaceholder[key].Code,
                  local: true,
                };
              }
            }

            for (const key in parsedData.detStandards) {
              if (window.CodbiPluginData.detStandards[key] === undefined) {
                window.CodbiPluginData.detStandards[key] = {
                  Description: parsedData.detStandards[key].Description,
                  classes: parsedData.detStandards[key].classes as { [name: string]: string },
                  globals: parsedData.detStandards[key].globals as { [name: string]: string },
                  Code: parsedData.detStandards[key].Code,
                  Active: false,
                  local: true,
                };
              }
            }
            // #region Merge API-Doc entries.
            // #region Update interface.
            window.CodbiPluginData.updateSVManager(window.CodbiPluginData.fslFunctionalities);
            window.CodbiPluginData.updateEPManager(window.CodbiPluginData.fslElementplaceholder);
            window.CodbiPluginData.populateStandards();
            // #endregion Update interface.
            const activeItems = this.activeTabItems;

            if (activeItems.length !== 0) {
              this.currentlySelectedTreeNode = activeItems[0];
              this._currentNodeData = this.currentlySelectedTreeNode.data;
            }

            this.synchronizing = false;
            this.synchronized = false;

            this.cdr.markForCheck();
          } catch (error) {
            console.error("Error parsing JSON file:", error);
          }
        };

        reader.readAsText(file);
      }

      // Reset so re-selecting the same file triggers "change" again.
      (event.target as HTMLInputElement).value = "";
    });
    // #endregion Register file to import selected handler.
    // #region Restore main panel sizes.
    const storedPanelSizes = localStorage.getItem("CodBi_LocalAPIDocManager_Splitter_PanelSizes");

    if (storedPanelSizes !== "undefined" && storedPanelSizes !== undefined && storedPanelSizes !== null) {
      this.Splitter.panelSizes = INSTANCE.tsCheck<Array<number>>(JSON.parse(storedPanelSizes), Array<number>);
    }
    // #endregion Restore main panel sizes.
  }
  // #endregion Initialization
  // #endregion Basics
  // #region Right Panel
  // #region Options
  /** Stores an {@link ElementRef } to the Dialogue to create a new CodBi local API Doc entry. */
  @ViewChild("CodBi_LocalAPIDoc_RightPanel_Options_Import_Dialogue")
  CodBi_LocalAPIDoc_RightPanel_Options_Import_Dialogue!: ElementRef;
  // #endregion Options
  // #region Tabs
  /** Stores the name of the currently active tab. */
  _activeTab: "Functionality" | "Elementplaceholder" | "Standard" = "Functionality";
  /**
   * Gets the name of the currently active tab.
   *
   * @returns The name of the currently active tab. */
  get activeTab(): "Functionality" | "Elementplaceholder" | "Standard" {
    return this._activeTab;
  }
  /**
   * Gets the {@link TreeNode }s of the currently active tab.
   *
   * @returns The requested {@link TreeNode }s. */
  protected get activeTabItems(): TreeNode[] {
    return this.activeTab === "Functionality"
      ? this.items
      : this.activeTab === "Elementplaceholder"
        ? this.itemsElementplaceholder
        : this.itemsStandard;
  }
  /**
   * Sets the currently selected tab.
   *
   * @param toSet The tab to set as currently active. */
  set activeTab(toSet: "Functionality" | "Elementplaceholder" | "Standard") {
    if (this._activeTab !== toSet) {
      this._activeTab = toSet;

      const remembered = this.lastSelectedNodePerTab[toSet];

      switch (this.activeTab) {
        case "Functionality":
          if (this.items.length === 0) {
            return;
          }

          this.currentlySelectedTreeNode = remembered ?? this.items[0];

          break;
        case "Elementplaceholder":
          if (this.itemsElementplaceholder.length === 0) {
            return;
          }

          this.currentlySelectedTreeNode = remembered ?? this.itemsElementplaceholder[0];
          break;
        case "Standard":
          if (this.itemsStandard.length === 0) {
            return;
          }

          this.currentlySelectedTreeNode = remembered ?? this.itemsStandard[0];

          break;
      }

      this._currentNodeData = this.currentlySelectedTreeNode.data;
    }
  }
  // #endregion Tabs
  // #region Description, Parameter, Classes, Globals & Notes
  // #region Notes
  /**
   * Makes the {@link HTMLTextAreaElement } resize automatically on input.
   *
   * @param event The {@link Event } received. */
  protected onInputNotes(event: Event) {
    const textarea = INSTANCE.tsCheck<HTMLTextAreaElement>(event.target, HTMLTextAreaElement);

    textarea.style.height = "auto";
    textarea.style.height = `${textarea.scrollHeight}px`;
  }
  /**
   * Makes the {@link HTMLTextAreaElement } of a condensed/detailed prompt resize automatically on
   * input and marks this {@link Manager } as not synchronized.
   *
   * @param event The {@link Event } received. */
  protected onInputPrompt(event: Event) {
    const textarea = INSTANCE.tsCheck<HTMLTextAreaElement>(event.target, HTMLTextAreaElement);

    textarea.style.height = "auto";
    textarea.style.height = `${textarea.scrollHeight}px`;

    this.synchronized = false;
  }
  // #endregion Notes
  // #region Form element types
  /**
   * The selectable FORMCYCLE **widget class** names a {@link Manager.TreeNodeData functionality} may be
   * applied to. Mirrors the server-side core-widget list (`InstalledFormcycleElements.CORE_WIDGETS`,
   * excluding the `XFunctionality` widget itself). */
  protected formElementTypeOptions: string[] = [
    "XTextField",
    "XTextArea",
    "XUpload",
    "XSelect",
    "XCheckbox",
    "XButtonList",
    "XSpan",
    "XImage",
    "XFieldSet",
    "XContainer",
    "XContainerInvisible",
    "XLine",
    "XSpacer",
    "XPage",
    "XHeader",
    "XFooter",
  ];
  /** Widget classes reported by the server (`CodBi_Mirror` → `action=widgets`): the core widgets plus
   *  every plugin-provided widget (e.g. `XMirror`, `XCaptcha`, `XFormula`). Empty until the fetch
   *  resolves. */
  protected installedFormElementTypes: string[] = [];
  /** Guards {@link fetchInstalledFormElementTypes } against duplicate requests. */
  private installedFormElementTypesRequested = false;
  /** The current filter query of the widget-class listing. */
  protected formElementTypeFilter = "";
  /**
   * The raw `supportedFormelementtypes` CSV that {@link cachedFormElementTypes } was derived from.
   * Used to keep {@link selectedFormElementTypes } returning a STABLE array reference. */
  private cachedFormElementsRaw: string | undefined;
  /**
   * Cached, STABLE array returned by {@link selectedFormElementTypes }.
   *
   * It MUST NOT be recreated on every getter call: the template binds it with
   * `[ngModel]="selectedFormElementTypes"`, and a brand-new array on every change-detection cycle
   * makes Angular treat the binding as perpetually changed, which drives an endless CD/write loop
   * and stalls the whole designer page (it froze the designer as soon as the bundle loaded). */
  private cachedFormElementTypes: string[] = [];
  /**
   * The {@link string[] } of widget class names currently assigned to the selected functionality
   * (derived from the `supportedFormelementtypes` value, empty = any).
   *
   * Returns a STABLE array reference that only changes when the underlying value actually changes; a
   * fresh array per call would stall the designer's change detection (it is bound via `[ngModel]`/
   * `*ngFor`). */
  protected get selectedFormElementTypes(): string[] {
    const data = this.currentlySelectedFunctionalityData;
    // The canonical key first, then the legacy `formElements` alias an older sync may have stored.
    const raw = data?.supportedFormelementtypes ?? data?.formElements;
    const key = Array.isArray(raw) ? raw.join(",") : String(raw ?? "");

    if (key !== this.cachedFormElementsRaw) {
      this.cachedFormElementsRaw = key;
      this.cachedFormElementTypes = this.parseFormElementTypes(raw);
    }
    return this.cachedFormElementTypes;
  }
  /**
   * The SORTED, FILTERED widget classes rendered as checkboxes: the core list merged with the
   * server-reported list ({@link installedFormElementTypes }) and the currently selected ones (so a
   * class stored in the CSV but absent from every list stays visible). Recomputed on access — safe
   * here because the template only iterates it (with a `trackBy`); the caution about fresh arrays
   * applies to `[ngModel]` bindings, not `*ngFor`. */
  protected get formElementTypesList(): string[] {
    const merged = new Set<string>();
    const add = (value: string | undefined | null): void => {
      const type = String(value ?? "").trim();
      if (type !== "" && type.toLowerCase() !== "xfunctionality") {
        merged.add(type);
      }
    };
    this.formElementTypeOptions.forEach(add);
    this.installedFormElementTypes.forEach(add);
    this.selectedFormElementTypes.forEach(add);
    const all = Array.from(merged).sort((a, b) => a.localeCompare(b));
    const query = this.formElementTypeFilter.trim().toLowerCase();
    return query === "" ? all : all.filter((type) => type.toLowerCase().includes(query));
  }
  /**
   * `trackBy` for the checkbox `*ngFor` (stable identity by the widget class name).
   *
   * @param _index The row index (unused).
   * @param type   The widget class name.
   *
   * @returns The identity key. */
  protected trackFormElementType(_index: number, type: string): string {
    return type;
  }
  /**
   * @param type The widget class name.
   *
   * @returns whether the widget class is currently selected for the node. */
  protected isFormElementTypeSelected(type: string): boolean {
    const wanted = type.toLowerCase();
    return this.selectedFormElementTypes.some((entry) => entry.toLowerCase() === wanted);
  }
  /**
   * Applies a new filter query to the widget-class listing.
   *
   * @param query The new filter string. */
  protected onFormElementTypeFilterChange(query: string): void {
    this.formElementTypeFilter = query ?? "";
  }
  /**
   * Toggles one widget class in/out of the selection.
   *
   * @param type  The widget class name.
   * @param event The checkbox change event. */
  protected onFormElementTypeToggle(type: string, event: Event): void {
    const checked = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).checked;
    const wanted = type.toLowerCase();
    const next = this.selectedFormElementTypes.filter((entry) => entry.toLowerCase() !== wanted);
    if (checked) {
      next.push(type);
    }
    this.setFormElementTypes(next);
  }
  /**
   * Persists the selected widget classes as a CSV string on
   * {@link currentlySelectedFunctionalityData }`.supportedFormelementtypes` (empty/absent ⇒ "any
   * element"), i.e. under the canonical key the designer reads and the export writes.
   *
   * @param selected The widget class names to persist. */
  private setFormElementTypes(selected: string[]): void {
    if (this.currentlySelectedFunctionalityData === undefined) {
      return;
    }
    const cleaned = this.parseFormElementTypes(selected);
    this.currentlySelectedFunctionalityData.supportedFormelementtypes =
      cleaned.length > 0 ? cleaned.join(", ") : undefined;
    // Drop the legacy alias so the two keys can never disagree.
    this.currentlySelectedFunctionalityData.formElements = undefined;
    this.synchronized = false;
  }
  /**
   * Normalizes a functionality's allowed FORMCYCLE widget classes (a CSV string or an array) into a
   * trimmed, de-duplicated array. Shared by the types UI, the sync payload and the load paths.
   *
   * @param raw The stored/pending value (`undefined`/empty ⇒ no restriction).
   *
   * @returns The normalized widget class names (empty ⇒ "any element"). */
  private parseFormElementTypes(raw: string | string[] | undefined | null): string[] {
    const parts = Array.isArray(raw) ? raw : String(raw ?? "").split(/[,\s]+/);
    const seen = new Set<string>();
    const result: string[] = [];
    for (const part of parts) {
      const type = String(part).trim();
      if (type === "" || seen.has(type.toLowerCase())) {
        continue;
      }
      seen.add(type.toLowerCase());
      result.push(type);
    }
    return result;
  }
  /**
   * Pushes the just-synced node data into the designer's LIVE
   * `window.CodbiPluginData.detFunctionalities`, so the element config panel already reflects the sync
   * on its next render. Only a NON-EMPTY type selection is pushed — an entry without any type is left
   * untouched so a built-in functionality's own applicability is never widened by an unrelated local
   * entry. The authoritative merge (including "cleared" selections) happens when the designer reloads
   * the stored doc (see `LocalDocInterface`).
   *
   * It also **REMOVES** the entries the sync no longer contains: a plugin-local element that was
   * deleted in the manager must leave the live registry as well, otherwise it disappears from the
   * config panel (whose listing is built from the synced data) but keeps being rendered by the
   * on-canvas CodBi markers, which resolve their sub-badges from `detFunctionalities` — the reported
   * "removed from the panel, still on the element" behaviour. Only entries flagged `local` are ever
   * removed, so a built-in functionality can never be pruned by a sync.
   *
   * @param detFunctionalities The `detFunctionalities` section of the just-synced payload. */
  private applyTypesToLiveRegistry(detFunctionalities: object): void {
    const registry = window.CodbiPluginData?.detFunctionalities;
    if (registry === undefined) {
      return;
    }
    const section = detFunctionalities as {
      [key: string]: { supportedFormelementtypes?: string | string[] } | undefined;
    };
    const live = registry as unknown as {
      [key: string]: { supportedFormelementtypes?: string | string[]; local?: boolean } | undefined;
    };
    // What the just-synced documentation still contains (compared case-insensitively, because the
    // registry keys are lowercased while the manager keeps the original casing).
    const synced = new Set<string>();
    for (const key in section) {
      synced.add(key.toLowerCase());
    }
    for (const key of Object.keys(live)) {
      const entry = live[key];
      if (entry?.local !== true) {
        continue;
      }
      if (synced.has(key.toLowerCase())) {
        continue;
      }
      delete live[key];
    }
    for (const key in section) {
      const entry = registry[key];
      if (entry === undefined) {
        continue;
      }
      const types = this.parseFormElementTypes(section[key]?.supportedFormelementtypes);
      if (types.length > 0) {
        entry.supportedFormelementtypes = types;
        entry.local = true;
      }
    }
  }
  /**
   * Fetches the FORMCYCLE widget classes installed on this system (the core widgets plus every
   * plugin-provided widget) from the `CodBi_Mirror` servlet (`action=widgets`) and merges them into
   * {@link formElementTypesList }. Runs at most once; failure is non-fatal (the core list remains). */
  protected fetchInstalledFormElementTypes(): void {
    if (this.installedFormElementTypesRequested) {
      return;
    }
    this.installedFormElementTypesRequested = true;
    try {
      const base =
        this.baseurl && this.baseurl !== ""
          ? this.baseurl
          : `${window.location.href.split("/").slice(0, 4).join("/")}/`;
      const url = `${base}plugin?name=CodBi_Mirror&action=widgets`;
      getJQuery()
        .ajax({ url, type: "GET", dataType: "json" })
        .done((data: unknown) => {
          if (Array.isArray(data)) {
            this.installedFormElementTypes = data
              .map((entry) => String(entry))
              .filter((entry) => entry !== "" && entry !== "XFunctionality");
            this.cdr.markForCheck();
          }
        })
        .fail(() => {
          /* keep the core list */
        });
    } catch {
      /* keep the core list */
    }
  }
  // #endregion Form element types
  // #region Short description
  /** The languages always offered in the short-description editor. */
  protected readonly summaryBaseLanguages: string[] = ["en", "de", "it"];
  /** Additional languages the user added in this session (beyond the base ones and the stored ones). */
  protected extraSummaryLanguages: string[] = [];
  /** The model of the "add language" input. */
  protected newSummaryLanguage = "";
  /** Cached `*ngFor` rows of the short-description editor. */
  private summaryRowsCache: { lang: string; text: string }[] = [];
  /** The signature {@link summaryRowsCache } was computed from (stable-array guard). */
  private summaryRowsSignature = "";

  /**
   * @returns the short-description map (e.g. `{ en, de, it, fr }`) of the currently selected node,
   * normalized to a fresh object (a legacy plain string is treated as the English/base value). */
  private get summaryMap(): I18nSummary {
    const raw = this.currentlySelectedFunctionalityData?.Summary;
    if (raw === undefined || raw === null) {
      return {};
    }
    if (typeof raw === "string") {
      return { en: raw };
    }
    return { ...raw };
  }
  /**
   * The editable short-description rows: one per base language (en/de/it), per language already stored
   * in the node's `Summary` map and per language added in this session — so descriptions can be authored
   * in ANY language. Cached so the `*ngFor` receives a stable array (recomputed only when the
   * underlying languages/texts actually change). */
  protected get summaryRows(): { lang: string; text: string }[] {
    const map = this.summaryMap;
    const languages = Array.from(
      new Set([...this.summaryBaseLanguages, ...this.extraSummaryLanguages, ...Object.keys(map)]),
    );
    const signature = JSON.stringify(languages.map((lang) => [lang, map[lang] ?? ""]));
    if (signature !== this.summaryRowsSignature) {
      this.summaryRowsSignature = signature;
      this.summaryRowsCache = languages.map((lang) => ({ lang, text: map[lang] ?? "" }));
    }
    return this.summaryRowsCache;
  }
  /**
   * `trackBy` for the short-description `*ngFor` (stable identity by the language code).
   *
   * @param _index The row index (unused).
   * @param row    The row.
   *
   * @returns The language code. */
  protected trackSummaryRow(_index: number, row: { lang: string }): string {
    return row.lang;
  }
  /**
   * @param lang The language code (e.g. `en`, `de`, `fr`).
   *
   * @returns the display label of the language (localized for the known base languages). */
  protected summaryLanguageLabel(lang: string): string {
    switch (lang.toLowerCase()) {
      case "en":
        return this.translocoService.translate("RP.Summary.EN");
      case "de":
        return this.translocoService.translate("RP.Summary.DE");
      case "it":
        return this.translocoService.translate("RP.Summary.IT");
      default:
        return lang.toUpperCase();
    }
  }
  /**
   * Persists the text of one language row.
   *
   * @param lang  The language code.
   * @param value The new text. */
  protected onSummaryChange(lang: string, value: string): void {
    this.setSummaryLanguage(lang, value);
  }
  /** Adds the language currently typed in the "add language" input (e.g. `fr` or `pt-BR`). */
  protected addSummaryLanguage(): void {
    const lang = (this.newSummaryLanguage ?? "").trim().toLowerCase();
    if (!/^[a-z]{2,3}(-[a-z0-9]{2,8})?$/.test(lang)) {
      return;
    }
    if (!this.summaryBaseLanguages.includes(lang) && !this.extraSummaryLanguages.includes(lang)) {
      this.extraSummaryLanguages.push(lang);
    }
    this.newSummaryLanguage = "";
    // Invalidate the cached rows so the new language appears immediately.
    this.summaryRowsSignature = "";
  }
  /**
   * Removes a user-added language row (and clears its value).
   *
   * @param lang The language code to remove. */
  protected removeSummaryLanguage(lang: string): void {
    if (this.summaryBaseLanguages.includes(lang)) {
      return;
    }
    this.extraSummaryLanguages = this.extraSummaryLanguages.filter((entry) => entry !== lang);
    this.setSummaryLanguage(lang, "");
    this.summaryRowsSignature = "";
  }
  /**
   * Stores (or, when blank, clears) one language's short description on the current node and marks the
   * documentation as not synchronized.
   *
   * @param lang  The language key (e.g. `en`, `de`, `fr`).
   * @param value The new text. */
  private setSummaryLanguage(lang: string, value: string): void {
    if (this.currentlySelectedFunctionalityData === undefined) {
      return;
    }
    const key = String(lang ?? "")
      .trim()
      .toLowerCase();
    if (key === "") {
      return;
    }
    const map = this.summaryMap;
    const text = String(value ?? "");
    if (text.trim() === "") {
      delete map[key];
    } else {
      map[key] = text;
    }
    this.currentlySelectedFunctionalityData.Summary = Object.keys(map).length > 0 ? map : undefined;
    this.synchronized = false;
  }
  /**
   * Normalizes a raw `Summary` value (a plain string or a per-language map) to an {@link I18nSummary }
   * map, dropping blank entries.
   *
   * @param value The raw value.
   *
   * @returns The normalized map, or **undefined** when nothing is set. */
  private normalizeSummary(value: unknown): I18nSummary | undefined {
    if (value === undefined || value === null) {
      return undefined;
    }
    if (typeof value === "string") {
      const text = value.trim();
      return text === "" ? undefined : { en: text };
    }
    if (typeof value !== "object" || Array.isArray(value)) {
      return undefined;
    }
    const out: I18nSummary = {};
    for (const [lang, text] of Object.entries(value as Record<string, unknown>)) {
      const trimmed = String(text ?? "").trim();
      if (trimmed !== "") {
        out[lang] = trimmed;
      }
    }
    return Object.keys(out).length > 0 ? out : undefined;
  }
  // #endregion Short description
  // #region Description
  /** Stores an {@link ElementRef } to the description {@link TinyMCE } fpr functionalities. */
  @ViewChild("CodBi_LocalAPIDoc_Functionalities_Description")
  CodBi_LocalAPIDoc_Functionalities_Description!: ElementRef;
  // #endregion Description
  /**
   * Handles the click on the button to add a {@link Manager.CommonApiParameter }
   * to the {@link currentlySelectedTreeNode }. This is used for adding parameter, classes and global variables.
   *
   * @param toAdd States whether a new parameter, class or global variable shall be added. */
  onClick_CodBi_LocalAPIDoc_RightPanel_AddParameter(toAdd: string) {
    if (this.currentlySelectedFunctionalityData === undefined) {
      return;
    }

    const finalToAdd = toAdd === undefined || toAdd === "parameter" ? "Parameter" : toAdd.toLowerCase();

    this.currentlySelectedTreeNode.data[finalToAdd].push(
      new CommonApiParameter(
        this.translocoService.translate("Input.Parameter.phName"),
        this.translocoService.translate("Input.Parameter.phDescription"),
      ),
    );

    this.synchronized = false;
  }
  /** Stores the actual data for restoring it on {@link onRowEditCancel }. */
  bufferParameter: Map<number, ApiParameter> = new Map<number, ApiParameter>();
  /**
   * Initiates the editing of a row by buffering the current row's value in {@link bufferParameter }.
   *
   * @param toEdit The current row's value. */
  onRowEditInit(toEdit: ApiParameter) {
    this.bufferParameter[toEdit.id] = new CommonApiParameter(
      toEdit.Name,
      toEdit.Description,
      toEdit.Prompt ?? "",
      toEdit.id,
      toEdit.Type ?? "",
      toEdit.Optional ?? false,
      toEdit.Variadic ?? false,
    );
  }
  /** States whether the parameter/class/global variable - name, that is currently being edited, is a valid one or not.*/
  protected currentNameValid = false;
  /** States whether the parameter/class/global variable - description, that is currently being edited, is a valid one or not.*/
  protected currentDescriptionValid = false;
  /**
   * Handles the setting of {@link Manager.currentNameValid }.
   *
   * @param event The {@link KeyboardEvent } received. */
  protected onKeyup_InputParametername(event: KeyboardEvent) {
    const inputControl = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);

    this.currentNameValid = (
      this.activeTab === "Elementplaceholder"
        ? /^([a-zA-Z0-9_$][a-zA-Z0-9_\-\,$]*\.)*[a-zA-Z0-9_$][a-zA-Z0-9\-\,_$]*(\.)?$/
        : REGEX.stdExp.property
    ).test(inputControl.value);
    // #region Check for already taken names
    if (this.currentNameValid) {
      let counter = 0;
      for (const name of this.currentlySelectedTreeNode.data[
        this.activeTab === "Functionality" || this.activeTab === "Elementplaceholder"
          ? "Parameter"
          : inputControl.getAttribute("typeToAdd").toLowerCase()
      ]) {
        if (name.Name === inputControl.value) {
          counter++;
        }

        if (counter === 2) {
          this.currentNameValid = false;

          break;
        }
      }
    }
    // #endregion Check for already taken names
  }
  /**
   * Handles the setting of {@link Manager.currentDescriptionValid }.
   *
   * @param event The {@link KeyboardEvent } received. */
  protected onKeyup_InputParameterdescription(event: KeyboardEvent) {
    const value = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement).value;

    this.currentDescriptionValid = value.length > 0 && value.length < 500;
  }
  /**
   * States whether the parameter's datatype is **enum**, which is the only datatype the option list
   * (that comma-separated list of allowed values) applies to — the options textarea is therefore only
   * rendered for such a parameter. The comparison is case- and whitespace-insensitive so a value that
   * was loaded in another casing still shows the editor.
   *
   * @param parameter The parameter row to inspect.
   *
   * @returns Whether the row's datatype is **enum**. */
  protected isEnumParameter(parameter: ApiParameter | undefined): boolean {
    return (
      String(parameter?.Type ?? "")
        .trim()
        .toLowerCase() === "enum"
    );
  }
  /**
   * Keeps the option list of an **enum** parameter free of line breaks. The options are edited in a
   * TEXTAREA (a single-line input was far too narrow for a realistic list), so pressing `ENTER` or
   * pasting a multi-line list would otherwise store `\r`/`\n` characters inside the option names.
   * Every line break is therefore turned into the comma separator (each line becomes one option) and
   * repeated blank lines collapse, so the stored value is always a single, comma-separated line.
   *
   * @param value     The raw textarea value emitted by `ngModelChange`.
   * @param parameter The parameter row being edited (its `Options` is updated in place). */
  protected onInput_ParameterOptions(value: string, parameter: ApiParameter) {
    parameter.Options = String(value ?? "")
      .replace(/\r\n?/g, "\n")
      .replace(/[ \t]*\n\s*/g, ", ")
      .replace(/(, ){2,}/g, ", ")
      .replace(/^\s*,\s*/, "");
  }
  /**
   * Handles the click on the Parameter's save row button.
   *
   * @param toSave          The actual data to save.
   * @param index           The index of the edited row as passed by angular.
   * @param typeOfDataToAdd The type of data to add, which is either "Classes", "Globals", "Parameter" or undefined (that will be treated the same as "Parameter"). */
  onRowEditSave(toSave: ApiParameter, index: number, typeOfDataToAdd: "Classes" | "Globals" | "Parameter" | undefined) {
    (typeOfDataToAdd === undefined || typeOfDataToAdd === "Parameter"
      ? this.currentlySelectedFunctionalityData.Parameter
      : typeOfDataToAdd.toLowerCase() === "classes"
        ? this.currentlySelectedFunctionalityData.classes
        : this.currentlySelectedFunctionalityData.globals)[index] = toSave;

    this.updateNodeToAPIDoc();

    this.synchronized = false;
  }
  /**
   * Restores the current row's value from {@link Manager.bufferParameter } Prior to reassigning
   * the {@link Manager._currentNodeData } in order to update the view.
   *
   * @param parameter The current row's value, which won't be used.
   * @param index     The current row's index. */
  onRowEditCancel(
    parameter: ApiParameter,
    index: number,
    typeOfDataToAdd: "Classes" | "Globals" | "Parameter" | undefined,
  ) {
    (typeOfDataToAdd === undefined || typeOfDataToAdd === "Parameter"
      ? this.currentlySelectedFunctionalityData.Parameter
      : typeOfDataToAdd.toLowerCase() === "classes"
        ? this.currentlySelectedFunctionalityData.classes
        : this.currentlySelectedFunctionalityData.globals)[index] = this.bufferParameter[parameter.id];

    this._currentNodeData = this._currentNodeData;
  }
  /**
   * Removes the current row from the {@link Manager._currentNode }'s {@link TreeNodeData.Parameter }.
   *
   * @param parameter The current row's value, that won't be used anyway. */
  onRowDelete(parameter: ApiParameter, toAdd?: string) {
    const prop = toAdd === undefined || toAdd === "Parameter" ? "Parameter" : toAdd.toLowerCase();

    this._currentNodeData[prop] = this._currentNodeData[prop].filter((candidate) => candidate.Name !== parameter.Name);

    this.updateNodeToAPIDoc();
    this._currentNodeData = this._currentNodeData;
    this.synchronized = false;
  }
  /**
   * Converts an object with keys and values into an array of objects,
   * where each object has a 'Name' property for the key and a 'Description' property for the value.
   *
   * @param toConvert The object to convert.
   * @returns An array of objects with 'Name' and 'Description' properties.
   */
  protected toDescriptiveArray(toConvert: ApiParameter[]): ApiParameter[] {
    if (this.activeTab !== "Elementplaceholder") {
      return Object.values(toConvert) as ApiParameter[];
    }
    const result: ApiParameter[] = [];

    for (const key in toConvert) {
      if (!/^([0-9_$][0-9_\-\,$]*\.)*[0-9_$][0-9\-\,_$]*(\.)?$/.test(toConvert[key].Name)) {
        toConvert[key].Name = key;
      }
    }

    return Object.values(toConvert) as ApiParameter[];
  }
  // #endregion Description, Parameter, Classes, Globals & Notes
  // #endregion Right Panel
  // #region Importing
  /**
   * Turns a local API Doc segment, consisting of a **Description**, **Parameter**s and optional **globals**
   * and **classes**, into a {@link TreeNode }.
   *
   * @param label             The {@link TreeNode }'s {@link TreeNode.label }.
   * @param segmentToConvert  The data of the segment to convert.
   *
   * @returns A {@link TreeNode } reflecting the given **segmentToConvert**. */
  /**
   * Populates the given {@link TreeNodeData } **nodeData** with the condensed/detailed prompts and
   * the per-item prompts stored in a local API-Doc segment (which may carry
   * the CondensedPrompt / DetailedPrompt properties and the ParameterPrompts /
   * GlobalPrompts / ClassPrompts name-to-prompt maps).
   *
   * @param nodeData The {@link TreeNodeData } to populate.
   * @param segment  The local API-Doc segment to read the prompts from. */
  protected populateNodePrompts(nodeData: TreeNodeData, segment: { [key: string]: unknown }): void {
    // Typed view of the dynamic API-Doc segment (index-signature access needs bracket notation).
    const prompts = segment as {
      ClassPrompts?: { [name: string]: string };
      CondensedPrompt?: unknown;
      DetailedPrompt?: unknown;
      GlobalPrompts?: { [name: string]: string };
      ParameterPrompts?: { [name: string]: string };
      Summary?: unknown;
    };

    nodeData.CondensedPrompt = (prompts.CondensedPrompt as string) ?? "";
    nodeData.DetailedPrompt = (prompts.DetailedPrompt as string) ?? "";
    // The short description (a plain string or a per-language map), normalized onto the node data.
    nodeData.Summary = this.normalizeSummary(prompts.Summary);

    const parameterPrompts = prompts.ParameterPrompts ?? {};
    for (const param of nodeData.Parameter ?? []) {
      param.Prompt = parameterPrompts[param.Name] ?? "";
    }
    const globalPrompts = prompts.GlobalPrompts ?? {};
    for (const global of nodeData.globals ?? []) {
      global.Prompt = globalPrompts[global.Name] ?? "";
    }
    const classPrompts = prompts.ClassPrompts ?? {};
    for (const cssClass of nodeData.classes ?? []) {
      cssClass.Prompt = classPrompts[cssClass.Name] ?? "";
    }
  }
  /**
   * Turns a local API Doc segment, consisting of a **Description**, **Parameter**s and optional
   * **globals** and **classes**, into a {@link TreeNode }.
   *
   * @param label             The {@link TreeNode }'s {@link TreeNode.label }.
   * @param segmentToConvert  The data of the segment to convert.
   *
   * @returns A {@link TreeNode } reflecting the given **segmentToConvert**. */
  protected toTreeNode(
    label: string,
    segmentToConvert: {
      Description: string;
      globals: object;
      classes: object;
      Parameter: object;
      code: string;
      CondensedPrompt?: string;
      DetailedPrompt?: string;
      ParameterPrompts?: { [key: string]: string };
      GlobalPrompts?: { [key: string]: string };
      ClassPrompts?: { [key: string]: string };
      /** The allowed FORMCYCLE widget classes (canonical key; an array or a CSV string). */
      supportedFormelementtypes?: string | string[];
      /** LEGACY alias written by an older sync. */
      formElements?: string | string[];
    },
  ): TreeNode {
    // The allowed widget classes must survive this round trip, under the canonical key.
    const formElementTypes = this.parseFormElementTypes(
      segmentToConvert.supportedFormelementtypes ?? segmentToConvert.formElements,
    );
    return {
      label: label,
      data: {
        Description: segmentToConvert.Description,
        globals: segmentToConvert.globals,
        classes: segmentToConvert.classes,
        Parameter: segmentToConvert.Parameter,
        code: segmentToConvert.code,
        CondensedPrompt: segmentToConvert.CondensedPrompt ?? "",
        DetailedPrompt: segmentToConvert.DetailedPrompt ?? "",
        supportedFormelementtypes: formElementTypes.length > 0 ? formElementTypes.join(", ") : undefined,
      },
    };
  }
  /**
   * Turns all local CodBi API-Doc elements within the given {@link object } **toConvert** into an proper
   * {@link Array } of {@link TreeNode }s.
   *
   * @param toConvert The local CodBi-API Doc elements to convert.
   *
   * @returns The requested {@link Array } oif {@link TreeNode }s representing the incoming local CodBi API-Doc
   *          elements **toConvert**. */
  protected toTreeNodes(toConvert: {
    [key: string]: {
      Description?: string;
      Parameter?: ApiParameter[];
      globals?: ApiParameter[];
      classes?: ApiParameter[];
      notes?: string;
      Code?: string;
      CondensedPrompt?: string;
      DetailedPrompt?: string;
      ParameterPrompts?: { [key: string]: string };
      GlobalPrompts?: { [key: string]: string };
      ClassPrompts?: { [key: string]: string };
      Signature?: ApiSignature;
      parameters?: { [name: string]: { type?: string } };
      /** The allowed FORMCYCLE widget classes (canonical key; an array or a CSV string). */
      supportedFormelementtypes?: string | string[];
      /** LEGACY alias written by an older sync. */
      formElements?: string | string[];
    };
  }): TreeNode[] {
    const root: TreeNode[] = [];
    const keys = Object.keys(toConvert);

    for (const key of keys) {
      const parts = key.split(".");
      let currentLevel: TreeNode[] = root;
      let parentNode: TreeNode | undefined = undefined;
      let currentPathKey: string = "";

      for (let i = 0; i < parts.length; i++) {
        const part = parts[i];
        const isLeaf = i === parts.length - 1;
        const existingNode = currentLevel.find((node) => node.label === part);

        if (existingNode) {
          parentNode = existingNode;
          currentLevel = existingNode.children;
          currentPathKey = existingNode.key || "";

          if (isLeaf) {
            existingNode.data = {
              Description: toConvert[key].Description,
              Parameter: [],
              globals: [],
              classes: [],
              Notes: "",
            };

            existingNode.data.Notes = toConvert[key].notes;
            existingNode.data.code = toConvert[key].Code;

            // The functionality's allowed widget classes (canonical key, legacy alias as fallback).
            const existingTypes = this.parseFormElementTypes(
              toConvert[key].supportedFormelementtypes ?? toConvert[key].formElements,
            );
            existingNode.data.supportedFormelementtypes =
              existingTypes.length > 0 ? existingTypes.join(", ") : undefined;

            for (const pKey in toConvert[key].Parameter) {
              DEFINED.tsCheck<Array<unknown>>(existingNode.data.Parameter).push({
                Name: pKey,
                Description: toConvert[key].Parameter[pKey],
              });
            }

            this.applySignatureToParameters(
              existingNode.data.Parameter as unknown as ApiParameter[],
              toConvert[key].Signature,
            );
            this.applyTypeMetaToParameters(
              existingNode.data.Parameter as unknown as ApiParameter[],
              toConvert[key].parameters,
            );
            for (const gKey in toConvert[key].globals) {
              DEFINED.tsCheck<Array<unknown>>(existingNode.data.globals).push({
                Name: gKey,
                Description: toConvert[key].globals[gKey],
              });
            }
            for (const cKey in toConvert[key].classes) {
              // Optimised class values may be objects `{ description, formelementtypes }`; the manager's
              // internal class rows are string-keyed, so squash down to the plain description string.
              DEFINED.tsCheck<Array<unknown>>(existingNode.data.classes).push({
                Name: cKey,
                Description: this.classDescriptionOf(toConvert[key].classes[cKey]),
              });
            }

            this.populateNodePrompts(existingNode.data, toConvert[key]);
          }
        } else {
          const newNode: TreeNode = {
            label: part,
            data: {
              Description: "",
              Parameter: [],
              globals: [],
              classes: [],
              Notes: "",
            },
            children: [],
            parent: parentNode,
          };

          const siblingIndex = currentLevel.length;

          newNode.data.Notes = toConvert[key].notes;
          newNode.data.code = toConvert[key].Code;

          if (currentPathKey === "") {
            newNode.key = siblingIndex.toString();
          } else {
            newNode.key = `${currentPathKey}-${siblingIndex}`;
          }

          currentPathKey = newNode.key;

          if (isLeaf) {
            newNode.data = {
              Description: toConvert[key].Description,
              Parameter: [],
              globals: [],
              classes: [],
              Notes: "",
            };

            newNode.data.Notes = toConvert[key].notes;
            newNode.data.code = toConvert[key].Code;

            // The functionality's allowed widget classes (canonical key, legacy alias as fallback).
            // MANDATORY order: this must run AFTER the `newNode.data = { … }` (re)assignment above —
            // setting it before that replacement would be wiped by it and the selection would come
            // back unchecked after every reload.
            const newTypes = this.parseFormElementTypes(
              toConvert[key].supportedFormelementtypes ?? toConvert[key].formElements,
            );
            newNode.data.supportedFormelementtypes = newTypes.length > 0 ? newTypes.join(", ") : undefined;

            for (const pKey in toConvert[key].Parameter) {
              DEFINED.tsCheck<Array<unknown>>(newNode.data.Parameter).push({
                Name: pKey,
                Description: toConvert[key].Parameter[pKey],
              });
            }

            this.applySignatureToParameters(
              newNode.data.Parameter as unknown as ApiParameter[],
              toConvert[key].Signature,
            );
            this.applyTypeMetaToParameters(
              newNode.data.Parameter as unknown as ApiParameter[],
              toConvert[key].parameters,
            );
            for (const gKey in toConvert[key].globals) {
              DEFINED.tsCheck<Array<unknown>>(newNode.data.globals).push({
                Name: gKey,
                Description: toConvert[key].globals[gKey],
              });
            }
            for (const cKey in toConvert[key].classes) {
              // Optimised class values may be objects `{ description, formelementtypes }`; the manager's
              // internal class rows are string-keyed, so squash down to the plain description string.
              DEFINED.tsCheck<Array<unknown>>(newNode.data.classes).push({
                Name: cKey,
                Description: this.classDescriptionOf(toConvert[key].classes[cKey]),
              });
            }

            this.populateNodePrompts(newNode.data, toConvert[key]);
          }

          currentLevel.push(newNode);

          parentNode = newNode;
          currentLevel = newNode.children;
        }
      }
    }

    return root;
  }
  /**
   * Invokes {@link Manager.generateTreeKeys } for every {@link TreeNode } **toGenerateIn**.
   *
   * @param toGenerateIn The {@link TreeNode }s to invoke {@link Manager.generateTreeKeys } for.
   *
   * @returns The {@link TreeNode }s **toGenerateIn**. */
  protected generateTreeKeysOfNodes(toGenerateIn: Array<TreeNode>): Array<TreeNode> {
    function assign(node: TreeNode, currentKey: string): void {
      node.key = currentKey;

      if (node.children) {
        node.children.forEach((child, index) => {
          const childKey = `${currentKey}-${index}`;
          assign(child, childKey);
        });
      }
    }

    toGenerateIn.forEach((node, index) => {
      const rootKey = String(index);
      assign(node, rootKey);
    });

    return toGenerateIn;
  }
  /**
   * Cultivates a "key" property within the {@link TreeNode } **toGenerateIn** and it'S {@link TreeNode.children }
   * corresponding to the relative position of the node within it's surrounding ones.
   *
   * @param toGenerateIn The {@link TreeNode } to generate the "key" properties in.
   *
   * @returns The {@link TreeNode } **toGenerateIn**. */
  protected generateTreeKeys(toGenerateIn: TreeNode): TreeNode {
    function assign(node: TreeNode, currentKey: string): void {
      node.key = currentKey;

      if (node.children) {
        node.children.forEach((child, index) => {
          const childKey = `${currentKey}-${index}`;
          assign(child, childKey);
        });
      }
    }

    assign(toGenerateIn, "0");

    return toGenerateIn;
  }
  /**
   * Invokes {@link Manager.linkParents } for every {@link TreeNode } in **toLink**.
   *
   * @param toLink The {@link TreeNode }s to invoke {@link Manager.linkParents } for.
   *
   * @returns The {@link TreeNode }s **toLink**.
   */
  protected linkParentsOfNodes(toLink: Array<TreeNode>): Array<TreeNode> {
    for (const node of toLink) {
      this.linkParents(node);
    }

    return toLink;
  }
  /**
   * Generates a "parent" property in each the {@link TreeNode } **toGenerateIn** and each of it's
   * {@link TreeNode.children } that way linking them to each other.
   *
   * @param toLink The {@link TreeNode } to link to it's {@link TreeNode.children }. */
  protected linkParents(toLink: TreeNode): TreeNode {
    for (const child of toLink.children) {
      child.parent = toLink;

      this.linkParents(child);
    }

    return toLink;
  }
  /**
   * Imports incoming {@link APIDocJSON } data into already existent {@link APIDoc_MergeableTreeNode } one.
   *
   * @param incomingData      The imported {@link APIDocJSON } to merge.
   * @param initialTreeObject The {@link APIDoc_MergeableTreeNode } data to import the **incomingData** into.
   *
   * @returns The resulting {@link APIDoc_MergeableTreeNode } data. */
  protected mergeDataIntoStructuredTree(
    incomingData: APIDocJSON,
    initialTreeObject: APIDoc_MergeableTreeNode = {},
  ): APIDoc_MergeableTreeNode {
    const mergedTree: APIDoc_MergeableTreeNode = { ...initialTreeObject };
    /**
     * Finds or creates a hierarchical path of {@link TreeNode }s within a given array of nodes.
     *
     * This function traverses the **nodes** array (and its children) based on the
     * dot-separated **fullLabel**. If a node in the path does not exist, it will be
     * created and added to the appropriate **children** array.
     *
     * @param nodes     The array of {@link TreeNode }s to search within or add to. This {@link Array }
     *                  (and its nested children arrays) will be modified in place if
     *                  new nodes need to be created.
     * @param fullLabel A dot-separated {@link string } representing the hierarchical path
     *                  to the target node (e.g., "Root.Child.Grandchild").
     *
     * @returns The topmost parent {@link TreeNode} that was passed as an argument.
     *          This will be the {@link TreeNode } corresponding to the last part of the **fullLabel**. */
    const getOrCreateNode = (nodes: TreeNode[], fullLabel: string): TreeNode => {
      const parts = fullLabel.split(".");
      let currentNodes = nodes;
      let targetNode: TreeNode | undefined;

      for (let i = 0; i < parts.length; i++) {
        const labelPart = parts[i];
        let node = currentNodes.find((n) => n.label === labelPart);

        if (!node) {
          node = { label: labelPart, children: [], data: { Description: "" } as TreeNodeData };

          currentNodes.push(node);
        }

        if (i === parts.length - 1) {
          targetNode = node;
        } else {
          currentNodes = node.children;
        }
      }

      return DEFINED.tsCheck<TreeNode>(targetNode);
    };
    /**
     * Helper to process incoming collection (globals, classes, Parameter) into an {@link Array } of objects
     * on the target node's data. Each object in the {@link Array } should ideally have a **Name** property.
     * Ensures the target property is always an {@link Array } and avoids adding duplicate items.
     *
     * @param targetData          The data object of the {@link TreeNode } where the collection will be stored.
     * @param propName            The name of the property to store (e.g., 'globals').
     * @param incomingCollection  The raw incoming data for this property (can be an {@link Array }, object, etc.). */
    const processToArrayCollection = (
      targetData: { [key: string]: Array<object> },
      propName: "globals" | "classes" | "Parameter",
      incomingCollection:
        | Array<object>
        | { Name: string | undefined; Description: string | undefined }
        | { [name: string]: string }
        // Optimised shape emitted by the build-time generator: `classes[class]` may be an object
        // `{ description?, formelementtypes? }` (or a plain string description).
        | { [name: string]: { description?: string; formelementtypes?: string[] } | string }
        | SimplifiedNamedItem[]
        | undefined,
    ) => {
      if (!Array.isArray(targetData[propName])) {
        targetData[propName] = [];
      }

      const currentArray = targetData[propName];

      if (incomingCollection !== undefined && incomingCollection !== null) {
        const itemsToAdd: { Name?: string; Description?: string; [key: string]: unknown }[] = [];
        // If incoming is already an array of items (e.g., [{ Name: "foo", Description: "bar" }])
        if (Array.isArray(incomingCollection)) {
          for (const item of incomingCollection) {
            if (
              typeof item === "object" &&
              item !== null &&
              (item as { [key: string]: unknown; Name?: string; Description?: string }).Name !== undefined
            ) {
              itemsToAdd.push(item as { [key: string]: unknown; Name?: string; Description?: string });
            }
          }
        } else if (typeof incomingCollection === "object") {
          if (
            incomingCollection.Name !== undefined &&
            (incomingCollection.Description !== undefined || Object.keys(incomingCollection).length > 1)
          ) {
            itemsToAdd.push(incomingCollection);
          } else {
            for (const nameKey in incomingCollection) {
              if (Object.prototype.hasOwnProperty.call(incomingCollection, nameKey)) {
                if (incomingCollection[nameKey] !== undefined && incomingCollection[nameKey] !== null) {
                  // Under the optimised shape a class value may be an object `{ description, formelementtypes }`;
                  // squash it to a plain string description so the manager's string-based tree keeps working.
                  itemsToAdd.push({
                    Name: nameKey,
                    Description: this.classDescriptionOf(incomingCollection[nameKey]),
                  });
                }
              }
            }
          }
        }

        for (const newItem of itemsToAdd) {
          // #region Check if an item with the same name already exists in currentArray...
          const exists = currentArray.some(
            (existingItem: object) => (existingItem as { Name?: string }).Name === newItem.Name,
          );
          // #endregion Check if an item with the same name already exists in currentArray...
          if (!exists) {
            currentArray.push(newItem);
          }
        }
      }
    };
    /**
     * Processes a specific section of API documentation data and integrates it
     * into a hierarchical tree structure.
     *
     * @param sectionName Specifies the top-level key within the resulting merged tree.
     * @param dataSection The actual data object for the specified **sectionName** from
     *                    the {@link APIDocJSON} structure. */
    const processComplexSection = (
      sectionName: "detStandards" | "detFunctionalities" | "detElementplaceholder",
      dataSection: APIDocJSON["detStandards"] | APIDocJSON["detFunctionalities"] | APIDocJSON["detElementplaceholder"],
    ) => {
      if (!mergedTree[sectionName]) {
        mergedTree[sectionName] = [];
      }

      const targetArray = DEFINED.tsCheck<TreeNode[]>(mergedTree[sectionName]);

      for (const key in dataSection) {
        if (Object.prototype.hasOwnProperty.call(dataSection, key)) {
          const item = dataSection[key];
          const itemNode = getOrCreateNode(targetArray, key);

          if (item.Description !== undefined && itemNode.data?.Description === undefined) {
            if (!itemNode.data) {
              itemNode.data = { Description: item.Description };
            } else {
              itemNode.data.Description = item.Description;
            }
          }

          if (!itemNode.data) {
            itemNode.data = {
              Description: "",
            };
          } else {
            if (item.Description !== undefined) {
              itemNode.data.Description = item.Description;
            } else {
              itemNode.data.Description = "";
            }
          }

          // The functionality's allowed widget classes (canonical key, legacy alias as fallback) must
          // survive an IMPORT too, otherwise the types selected in the manager are silently dropped.
          const importedTypes = this.parseFormElementTypes(item.supportedFormelementtypes ?? item.formElements);
          if (importedTypes.length > 0) {
            itemNode.data.supportedFormelementtypes = importedTypes.join(", ");
          }

          processToArrayCollection(itemNode.data, "globals", item.globals);
          processToArrayCollection(itemNode.data, "classes", item.classes);
          processToArrayCollection(itemNode.data, "Parameter", item.Parameter);
          this.populateNodePrompts(itemNode.data, item as unknown as { [key: string]: unknown });
        }
      }
    };

    if (incomingData.detStandards) {
      processComplexSection("detStandards", incomingData.detStandards);
    }

    if (incomingData.detFunctionalities) {
      processComplexSection("detFunctionalities", incomingData.detFunctionalities);
    }

    if (incomingData.detElementplaceholder) {
      processComplexSection("detElementplaceholder", incomingData.detElementplaceholder);
    }

    // #region Parse file listing fields (handles both JSON arrays and legacy CSV strings).
    const parseFileList = (raw: string): string[] => {
      let text = raw;

      try {
        const parsed = JSON.parse(raw);

        if (Array.isArray(parsed)) {
          return parsed;
        }

        if (typeof parsed === "string") {
          text = parsed;
        }
      } catch {
        // Not valid JSON — fall back to CSV split.
      }

      return text
        .split(",")
        .map((s) => s.trim())
        .filter((s) => s.length > 0);
    };

    if (incomingData.fileListing) {
      mergedTree.fileListing = parseFileList(incomingData.fileListing);
    }

    if (incomingData.fslElementplaceholder) {
      mergedTree.fslElementplaceholder = parseFileList(incomingData.fslElementplaceholder);
    }

    if (incomingData.fslFunctionalities) {
      mergedTree.fslFunctionalities = parseFileList(incomingData.fslFunctionalities);
    }
    // #endregion Parse file listing fields (handles both JSON arrays and legacy CSV strings).

    return mergedTree;
  }
  // #endregion Importing
  // #region Dialogues
  // #region CodBi_LocalAPIDoc_New
  protected onKeyup_CodBi_LocalAPIDoc_New(event: KeyboardEvent) {
    if (event.key === "Escape") {
      this.CodBi_LocalAPIDoc_New_Panel_Close.nativeElement.click();
    }
  }
  // #endregion CodBi_LocalAPIDoc_New
  // #endregion Dialogues
}
// #endregion Classes
/** Defines an item with a name and an optional description. */
interface ItemWithDescription {
  Name: string;
  Description?: string;
}
