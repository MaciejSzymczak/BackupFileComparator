# Backup File Comparator

The tool compares a **backup** CSV file (an older export, typically a huge file with a full data export produced by a tool like OwnBackup) with the **current data** CSV file (a fresh export of the same object). It writes a **correction file**: for every record, the columns that changed, with the current (`NEW_`) and the backup (`OLD_`) value. The correction file can be used to restore data that was overwritten by mistake: load it with Data Loader to put the old values back.

Any CSV file with an `Id` column works: Salesforce Data Loader exports, OwnBackup exports, and similar. The files are streamed, so backups with millions of records are fine.

## Contents

- [How it works](#how-it-works)
- [Requirements and files](#requirements-and-files)
- [Running it](#running-it)
- [Parameters](#parameters)
- [Example](#example)
- [Restoring the values with Data Loader](#restoring-the-values-with-data-loader)
- [Details](#details)
- [Developing: Eclipse, VS Code, build](#developing-eclipse-vs-code-build)
- [Author](#author)

## How it works

```
 INPUT1 Backup ──────┐
 INPUT2 Ids to check ├──► compare by Id ──► OUTPUT1 Correction        (NEW_/OLD_ values of the changed columns)
 INPUT3 Current data ┘                      OUTPUT2 RedundantInBackup (backup records not among the Ids to check)
                                            OUTPUT3 MissingInBackup   (Ids to check that are not in the backup)
                                            Summary                   (number of records of every file)
```

1. Every input file is first cleaned with `EOLCleaner.jar`, which turns line breaks inside values into spaces. It writes temporary `*.noeol` copies, which are deleted at the end.
2. **Ids to check** (INPUT2, optional): only these records are compared. If it's blank, every record of the current data is compared.
3. Records are matched by `Id`, and columns are matched by name, so the column order may differ.
4. A column that differs in at least one record gets a `NEW_<column>` and an `OLD_<column>` column in the correction file.
5. The **Columns not compared** are skipped. These are columns that every update changes, such as `SystemModstamp`.

## Requirements and files

- **Java 11 or newer.** If `java -version` works, you're set.
- **`BackupFileComparator.jar` and `EOLCleaner.jar` must be in the same folder.** If you copy the tool somewhere else, copy both.

| File / folder | What it is |
|---|---|
| `BackupFileComparator.jar` | The program: double-click it, or run it with `java -jar` |
| `EOLCleaner.jar` | Removes line breaks inside CSV values; used by the program |
| `examples/` | Example input files and the output files they produce |
| `src/` | Source code |
| `build.cmd` | Builds `BackupFileComparator.jar` from `src/` |
| `.project`, `.classpath`, `.settings/` | Eclipse project files |
| `.vscode/` | VS Code launch configurations and build task |

## Running it

### In a window

Double-click `BackupFileComparator.jar`, or run it without parameters:

```
java -jar BackupFileComparator.jar
```

![The Backup File Comparator window](docs/window.png)

The window has one field per parameter, each with a short explanation. Use **Browse...** to pick a file, then click **Run comparison**. The program output appears at the bottom.

- **Copy command line**: copies the same run as a command, for scripts.
- **Open folder**: opens the output folder.
- **Defaults**: resets every field.
- **About / contact**: shows the author and the contact link.

The window remembers the last values you used.

### On the command line

```
java -jar BackupFileComparator.jar --dir "C:\Data\Restore" --backup Backup.csv --checkIds CheckIds.csv --current Current.csv
java -jar BackupFileComparator.jar --help
```

Parameters are written as `--name value` or `--name=value`. The exit code is `0` when the run succeeds, `1` when it fails, and `2` when the parameters are wrong.

## Parameters

| Parameter | Required | Default | Meaning |
|---|---|---|---|
| `--dir` | no | `<your home>\Documents\BackupFileComparator` | Working folder. File names are relative to it (full paths work too); output files are written here. |
| `--backup` | **yes** | | INPUT1. The old export: the values to restore. |
| `--checkIds` | no | *(blank)* | INPUT2. CSV file with the Ids to compare: column `Id`, or a file with only one column. Blank means every record of the current data. |
| `--current` | **yes** | | INPUT3. The current export of the same object. |
| `--correction` | no | `Correction.csv` | OUTPUT1. The correction file. |
| `--redundant` | no | `RedundantInBackup.csv` | OUTPUT2. Backup records whose Id isn't among the Ids to check. |
| `--missing` | no | `MissingInBackup.csv` | OUTPUT3. Ids to check that aren't in the backup, so they can't be restored. |
| `--summary` | no | `Summary.csv` | Number of records of every input and output file. |
| `--notCompared` | no | `LastModifiedById,LastModifiedDate,SystemModstamp` | Columns left out of the comparison: comma separated, case insensitive. Use `--notCompared=` (empty) to compare every column. |

Existing output files are overwritten. An output file can't have the same name as an input file.

## Example

The files are in [`examples/`](examples). Run:

```
java -jar BackupFileComparator.jar --dir examples --backup Backup.csv --checkIds CheckIds.csv --current Current.csv
```

### Inputs

**`Backup.csv`** (INPUT1): the export taken before the mistake.

```csv
"Id","Name","Phone","Industry","LastModifiedById","LastModifiedDate","SystemModstamp"
"001000000000001AAA","Alpha Ltd","+44 20 1111 1111","Media","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-10T08:00:00.000Z"
"001000000000002AAA","Beta GmbH","+49 30 2222 2222","Finance","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-10T08:00:00.000Z"
"001000000000003AAA","Gamma SA","+33 1 3333 3333","Retail","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-10T08:00:00.000Z"
"001000000000004AAA","Delta AB","+46 8 4444 4444","Energy","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-10T08:00:00.000Z"
```

**`CheckIds.csv`** (INPUT2): the records that were affected.

```csv
"Id"
"001000000000001AAA"
"001000000000002AAA"
"001000000000003AAA"
"001000000000005AAA"
```

**`Current.csv`** (INPUT3): the export after the mistake. The columns are in a different order, and three values changed.

```csv
"Id","Industry","Name","Phone","LastModifiedById","LastModifiedDate","SystemModstamp"
"001000000000001AAA","Media","Alpha Ltd","+44 20 9999 9999","005000000000009AAA","2026-05-13T10:15:00.000Z","2026-05-13T10:15:00.000Z"
"001000000000002AAA","Finance","Beta GmbH","+49 30 2222 2222","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-13T10:15:00.000Z"
"001000000000003AAA","Wholesale","Gamma Group SA","+33 1 3333 3333","005000000000009AAA","2026-05-13T10:15:00.000Z","2026-05-13T10:15:00.000Z"
"001000000000005AAA","Media","Epsilon Oy","+358 9 5555 5555","005000000000001AAA","2026-05-11T09:00:00.000Z","2026-05-11T09:00:00.000Z"
"001000000000006AAA","Retail","Zeta AS","+47 2 6666 6666","005000000000001AAA","2026-05-11T09:00:00.000Z","2026-05-11T09:00:00.000Z"
```

### Outputs

**`Correction.csv`** (OUTPUT1): one row per Id to check that is in the backup.

| ID | LastModifiedById | LastModifiedDate | Differences | NEW_Name | OLD_Name | NEW_Phone | OLD_Phone | NEW_Industry | OLD_Industry |
|---|---|---|---|---|---|---|---|---|---|
| 001000000000001AAA | 005000000000009AAA | 2026-05-13T10:15:00.000Z | Phone | N/A | Alpha Ltd | +44 20 9999 9999 | +44 20 1111 1111 | N/A | Media |
| NO_CHANGES_001000000000002AAA | 005000000000001AAA | 2026-05-10T08:00:00.000Z | | N/A | Beta GmbH | N/A | +49 30 2222 2222 | N/A | Finance |
| 001000000000003AAA | 005000000000009AAA | 2026-05-13T10:15:00.000Z | Name Industry | Gamma Group SA | Gamma SA | N/A | +33 1 3333 3333 | Wholesale | Retail |

- **Differences**: the columns that changed in that record.
- **`NEW_` = `N/A`**: this column has the same value as in the backup.
- **`NO_CHANGES_` prefix**: the record didn't change. The Id is made invalid so it can't be updated by accident.
- **`LastModifiedById` / `LastModifiedDate`**: taken from the current data, so they show who changed the record and when.

**`RedundantInBackup.csv`** (OUTPUT2): in the backup, but not among the Ids to check.

```csv
"Id","Name","Phone","Industry","LastModifiedById","LastModifiedDate","SystemModstamp"
"001000000000004AAA","Delta AB","+46 8 4444 4444","Energy","005000000000001AAA","2026-05-10T08:00:00.000Z","2026-05-10T08:00:00.000Z"
```

**`MissingInBackup.csv`** (OUTPUT3): Ids to check that aren't in the backup.

```csv
"Id"
"001000000000005AAA"
```

**`Summary.csv`**:

```csv
Run,Role,File,Records
1,INPUT1_BACKUP,"Backup.csv",4
1,INPUT2_CHECKIDS,"CheckIds.csv",4
1,INPUT3_CURRENT_DATA,"Current.csv",5
1,OUTPUT1_CORRECTION,"Correction.csv",3
1,OUTPUT2_REDUNDANT_IN_BACKUP,"RedundantInBackup.csv",1
1,OUTPUT3_MISSING_IN_BACKUP,"MissingInBackup.csv",1
```

**Console output**:

```
=== Backup.csv x CheckIds.csv x Current.csv
  EOLCleaner: Backup.csv -> Backup.csv.noeol
  EOLCleaner: Current.csv -> Current.csv.noeol
  EOLCleaner: CheckIds.csv -> CheckIds.csv.noeol
  INPUT3_CURRENT_DATA Current.csv: 5 records, 3 of the 3 Ids to check found
  OUTPUT1_CORRECTION Correction.csv: 3 records, 3 different columns (of 4 compared):
    Name: different in 1 records
    Phone: different in 1 records
    Industry: different in 1 records
  INPUT1_BACKUP Backup.csv: 4 records
  INPUT2_CHECKIDS CheckIds.csv: 4 distinct Ids to check
  OUTPUT2_REDUNDANT_IN_BACKUP RedundantInBackup.csv: 1 records
  OUTPUT3_MISSING_IN_BACKUP MissingInBackup.csv: 1 records
Deleted Backup.csv.noeol
Deleted Current.csv.noeol
Deleted CheckIds.csv.noeol
...
Processing time: 1.3 seconds
```

**Without `--checkIds`**, every record of `Current.csv` is compared. `MissingInBackup.csv` then lists the current records whose Id isn't in the backup: in this example, `...005AAA` and `...006AAA`.

## Restoring the values with Data Loader

1. Open `Correction.csv` and review the **Differences** column. Delete the rows and columns you don't want to restore.
2. In Data Loader, choose **Update** and select `Correction.csv`.
3. Map `ID` to `Id`, and each `OLD_<column>` to `<column>`. Don't map the `NEW_` columns.
4. Rows whose Id starts with `NO_CHANGES_` fail with "invalid Id". That is intended: nothing needs restoring for them.

## Details

- **Encoding**: files are read and written as ISO-8859-1, which keeps every byte as it is. UTF-8 content passes through unchanged, and a UTF-8 BOM in the header is ignored.
- **Ids**: matched exactly. Salesforce 18-character Ids are case sensitive. If an Id is in the backup more than once, only the first record is used (a warning is printed).
- **Line endings**: output files keep the line ending of the input files (Windows or Unix).
- **Not found**: if no Id to check is in the current data, the correction file gets the backup records unchanged (a warning is printed).
- **Several comparisons in one run**: the `BackupComparator` class can call `process(...)` several times before `finish()`. See its class comment.

## Developing: Eclipse, VS Code, build

The project needs no build tool: the plain Java sources are in `src/` (default package). It is set to Java 11, and any newer JDK works too.

| Class | What it does |
|---|---|
| `BackupFileComparator` | Main class: the window when there are no parameters, otherwise the command line |
| `Options` | The parameters: parsing, defaults, checks, `--help` text |
| `ComparatorGui` | The window (Swing) |
| `BackupComparator` | The comparison itself |

### Eclipse

1. **File > Import... > General > Existing Projects into Workspace**, then select this folder. The project is called **Backup File Comparator**.
2. Right-click `src/BackupFileComparator.java` and choose **Run As > Java Application**. This opens the window.
3. For the command line, use **Run Configurations... > Arguments** and add, for example, `--dir examples --backup Backup.csv --checkIds CheckIds.csv --current Current.csv`. The working directory is the project folder.

### VS Code

1. Install the **Extension Pack for Java** (`vscjava.vscode-java-pack`); VS Code suggests it when you open the folder.
2. **File > Open Folder...** and select this folder. The Eclipse project files are recognized.
3. In **Run and Debug**, start **Backup File Comparator (window)**, or **(example, command line)** for the example above.

### Build the jar

Run `build.cmd` from a command prompt, or in VS Code use **Terminal > Run Build Task**. It compiles `src/` and creates `BackupFileComparator.jar`. It needs `javac` and `jar` from a JDK 11+, either on the `PATH` or under `JAVA_HOME`.

## Author

**Maciej Szymczak**: [LinkedIn](https://www.linkedin.com/in/maciej-szymczak-a818a011/)
