const fs = require('node:fs');
const path = require('node:path');

// The package's JS API as one line per declaration: what an app imports from this package and writes in app.json.
//
// It reads the built declarations, so run `npm run build` first; `npm test` does.
//
//   node scripts/js-api.js          checks api/react-native-calling.api against the declarations
//   node scripts/js-api.js --update writes it
//
// It's the JS side of the Kotlin API files (kmp/sdk/**/api/): committed, and compared at release by
// scripts/check-api-since-release.sh. An app reads the fields of what this package hands it, such as a call state's
// `status`, so a type is listed field by field: a field that's renamed or removed is a line that's gone, and
// the app would only find out when it runs.
//
// A line is `<entry> <kind> <name><signature>`.

const sdkRoot = path.resolve(__dirname, '..');
const API_FILE = path.join(sdkRoot, 'api', 'react-native-calling.api');

/** Where the API is declared. `only` keeps an entry to the names an app uses, where the file exports more. */
const ENTRIES = [
  { entry: 'calling', declarations: 'build/index.d.ts' },
  { entry: 'plugin', declarations: 'plugin/src/options.ts', only: ['LokalCallingPluginProps'] },
];

const HEADER = [
  "// @lokal-dev/react-native-calling's JS API. `calling` is the package itself, `plugin` is the options its",
  '// config plugin takes in app.json.',
  '// Written by `npm run api:update`. Within a release line a line here is only ever added.',
];

function dump(root = sdkRoot) {
  const ts = require('typescript');
  const files = ENTRIES.map(({ declarations }) => path.join(root, declarations));
  for (const file of files) if (!fs.existsSync(file)) throw new Error(`${file} is missing.`);
  const program = ts.createProgram(files, { skipLibCheck: true, types: [], moduleResolution: ts.ModuleResolutionKind.Bundler, module: ts.ModuleKind.ESNext });
  const checker = program.getTypeChecker();

  // Types are printed as they're written, and not as the compiler would print them from what it worked out: it
  // orders the parts of a union by when it first met each, so moving a declaration could change a line that says
  // the same. The printer drops comments and lays a type out one way however the file does; its lines are then
  // joined, which leaves the inside of a string as it is.
  const printer = ts.createPrinter({ removeComments: true });
  const written = (node) => printer.printNode(ts.EmitHint.Unspecified, node, node.getSourceFile()).replace(/\s*\n\s*/g, ' ');
  const callText = (declaration) =>
    `${declaration.typeParameters ? `<${declaration.typeParameters.map(written).join(', ')}>` : ''}` +
    `(${declaration.parameters.map(written).join(', ')})${declaration.type ? `: ${written(declaration.type)}` : ''}`;
  const isReadonly = (member) => (ts.getCombinedModifierFlags(member) & ts.ModifierFlags.Readonly) !== 0;
  /** `name(params): result` for something callable, `name: type` for the rest, `name?` when it's optional. */
  const memberText = (owner, member) => {
    const readonly = isReadonly(member) ? 'readonly ' : '';
    if (ts.isIndexSignatureDeclaration(member)) return `${owner}${readonly ? '.readonly ' : ''}[${written(member.parameters[0].type)}]: ${written(member.type)}`;
    if (!member.name) throw new Error(`${owner} has a member this script doesn't list yet: ${written(member)}`);
    const name = `${owner}.${readonly}${member.name.getText()}${member.questionToken ? '?' : ''}`;
    if (ts.isMethodSignature(member)) return name + callText(member);
    if (ts.isPropertySignature(member) && member.type) return `${name}: ${written(member.type)}`;
    throw new Error(`${owner} has a member this script doesn't list yet: ${written(member)}`);
  };
  const unsupported = (name, what) => new Error(`${name} is ${what}, which this script doesn't list yet. Teach it before exporting one.`);

  const lines = [];
  ENTRIES.forEach(({ entry, only }, index) => {
    const source = program.getSourceFile(files[index]);
    const module = checker.getSymbolAtLocation(source);
    for (const exported of module ? checker.getExportsOfModule(module) : []) {
      if (only && !only.includes(exported.name)) continue;
      const symbol = exported.flags & ts.SymbolFlags.Alias ? checker.getAliasedSymbol(exported) : exported;
      const name = exported.name;
      const add = (line) => lines.push(`${entry} ${line}`);
      // A name can be a value and a type at once, as a class is, so each declaration is listed for what it is.
      for (const declaration of symbol.declarations ?? []) {
        if (ts.isFunctionDeclaration(declaration)) {
          add(`function ${name}${callText(declaration)}`);
        } else if (ts.isVariableDeclaration(declaration)) {
          if (!declaration.type) throw unsupported(name, 'a constant with no type written');
          if (ts.isTypeLiteralNode(declaration.type)) {
            // An object written out in place, such as LokalCalling, is listed member by member.
            add(`const ${name}`);
            declaration.type.members.forEach((member) => add(`member ${memberText(name, member)}`));
          } else {
            add(`const ${name}: ${written(declaration.type)}`);
          }
        } else if (ts.isTypeAliasDeclaration(declaration) || ts.isInterfaceDeclaration(declaration)) {
          if (declaration.typeParameters?.length) throw unsupported(name, 'a type with parameters');
          const body = ts.isInterfaceDeclaration(declaration) ? declaration : declaration.type;
          // What an interface extends is part of its line: its fields aren't listed here when it isn't exported.
          const parents = ts.isInterfaceDeclaration(declaration) && declaration.heritageClauses ? ` ${declaration.heritageClauses.map((clause) => written(clause).trim()).join(' ')}` : '';
          if (ts.isUnionTypeNode(body)) {
            // One line per alternative, so a new one is an added line and a changed one is a line that's gone.
            add(`type ${name}`);
            body.types.forEach((alternative) => add(`variant ${name} = ${written(alternative)}`));
          } else if (ts.isInterfaceDeclaration(body) || ts.isTypeLiteralNode(body)) {
            add(`type ${name}${parents}`);
            body.members.forEach((member) => add(`field ${memberText(name, member)}`));
          } else {
            add(`type ${name} = ${written(body)}`);
          }
        } else if (ts.isClassDeclaration(declaration)) {
          if (declaration.typeParameters?.length || declaration.heritageClauses?.length) throw unsupported(name, 'a class with parameters or a parent');
          // A class is listed by what an app can reach: private members aren't part of the API.
          add(`class ${name}`);
          for (const member of declaration.members) {
            const flags = ts.getCombinedModifierFlags(member);
            if (flags & ts.ModifierFlags.Private) continue;
            if (flags & ts.ModifierFlags.Protected) throw unsupported(name, 'a class with a protected member');
            const owner = flags & ts.ModifierFlags.Static ? `${name}.static ` : `${name}.`;
            const readonly = flags & ts.ModifierFlags.Readonly ? 'readonly ' : '';
            if (ts.isConstructorDeclaration(member)) add(`member ${name}.constructor(${member.parameters.map(written).join(', ')})`);
            else if (ts.isMethodDeclaration(member)) add(`member ${owner}${member.name.getText()}${callText(member)}`);
            else if (ts.isGetAccessorDeclaration(member) && member.type) add(`member ${owner}get ${member.name.getText()}: ${written(member.type)}`);
            else if (ts.isPropertyDeclaration(member) && member.type) add(`member ${owner}${readonly}${member.name.getText()}${member.questionToken ? '?' : ''}: ${written(member.type)}`);
            else throw new Error(`${name} has a member this script doesn't list yet: ${written(member)}`);
          }
        } else {
          throw unsupported(name, `a ${ts.SyntaxKind[declaration.kind]}`);
        }
      }
    }
  });
  return [...HEADER, ...lines.sort()].join('\n') + '\n';
}

module.exports = { dump, API_FILE };

if (require.main === module) {
  const actual = dump();
  if (process.argv.includes('--update')) {
    fs.mkdirSync(path.dirname(API_FILE), { recursive: true });
    fs.writeFileSync(API_FILE, actual);
    console.log(`Wrote ${path.relative(sdkRoot, API_FILE)}`);
  } else {
    const expected = fs.existsSync(API_FILE) ? fs.readFileSync(API_FILE, 'utf8') : '';
    if (expected !== actual) {
      const had = new Set(expected.split('\n'));
      const has = new Set(actual.split('\n'));
      const gone = [...had].filter((line) => line && !has.has(line)).map((line) => `- ${line}`);
      const added = [...has].filter((line) => line && !had.has(line)).map((line) => `+ ${line}`);
      console.error(`The package's JS API changed from ${path.relative(sdkRoot, API_FILE)}:\n${[...gone, ...added].join('\n')}\n` +
        'A removed or changed line breaks apps built on the old version. After a deliberate change, run npm run api:update and commit it.');
      process.exit(1);
    }
    console.log("The package's JS API matches api/react-native-calling.api.");
  }
}
