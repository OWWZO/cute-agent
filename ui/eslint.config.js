import js from '@eslint/js'
import globals from 'globals'
import reactHooks from 'eslint-plugin-react-hooks'
import reactRefresh from 'eslint-plugin-react-refresh'
import eslintConfigPrettier from 'eslint-config-prettier'
import tseslint from 'typescript-eslint'

export default tseslint.config(
  {
    ignores: ['dist', 'dist-doc', 'docs', 'build', 'coverage', 'node_modules', '*.min.js'],
  },
  {
    extends: [js.configs.recommended, ...tseslint.configs.recommended],
    files: ['**/*.{ts,tsx}'],
    languageOptions: {
      ecmaVersion: 2020,
      globals: {
        ...globals.browser,
      },
    },
    plugins: {
      'react-hooks': reactHooks,
      'react-refresh': reactRefresh,
    },
    rules: {
      ...reactHooks.configs.recommended.rules,
      'react-refresh/only-export-components': [
        'warn',
        { allowConstantExport: true },
      ],
    },
  },
  {
    // 构建脚本与配置文件（scripts/*.mjs、*.config.js 等）
    extends: [js.configs.recommended],
    files: ['**/*.{js,jsx,mjs,cjs}'],
    languageOptions: {
      ecmaVersion: 2020,
      globals: {
        ...globals.node,
      },
    },
  },
  {
    // 遗留代码里既有显式 any，逐文件登记而不是关闭全局规则
    files: [
      'src/components/ActionPanel/fileContentRender.test.ts',
      'src/components/ActionPanel/useMsgTypes.ts',
      'src/components/ActionView/workspaceFiles.test.ts',
      'src/components/ChatView/layout.test.tsx',
      'src/components/DataChat/Card.tsx',
      'src/components/DataChat/SimpleTable.tsx',
      'src/components/ai-elements/prompt-input/useSpeechRecognition.ts',
      'src/pages/FeaturedConversationDetail/view.test.tsx',
      'src/services/index.ts',
      'src/utils/askUserRestore.test.ts',
      'src/utils/chat.test.ts',
      'src/utils/conversationHistory.test.ts',
      'src/utils/taskArtifacts.ts',
      'src/utils/utils.ts',
    ],
    rules: {
      '@typescript-eslint/no-explicit-any': 'off',
    },
  },
  {
    // 架构边界（降熵 P0 批次4）：禁止反向边 components/services→pages、
    // types/utils→services。静态 import 用 no-restricted-imports，动态
    // import() 与 inline import() 类型用 no-restricted-syntax 补齐，
    // 否则 hover 预取、类型引用都能绕过。存量 utils→services（17 条边、
    // 10 文件，与 services→utils 15 条构成双向环，拆环要动 request/origin/
    // authTransport 分层）登记在 eslint-suppressions.json，只许减少：
    // 清掉存量后跑 `pnpm exec eslint . --prune-suppressions` 收缩基线，
    // 新增同类 import 会让 lint 变红。页面预载走 @/router/preload，
    // 共享类型下沉到 services/*Types 或 types/，不要再反向引用。
    files: [
      'src/components/**/*.{ts,tsx}',
      'src/services/**/*.{ts,tsx}',
    ],
    rules: {
      'no-restricted-imports': [
        'error',
        {
          patterns: [
            {
              group: ['@/pages', '@/pages/**', '**/pages', '**/pages/**'],
              message:
                'components/services 不得 import pages（反向边）。页面预载走 @/router/preload，共享类型下沉到 services/*Types 或 types/。',
            },
          ],
        },
      ],
      'no-restricted-syntax': [
        'error',
        {
          selector: "ImportExpression[source.value=/(^|[/])pages([/]|$)/]",
          message:
            'components/services 不得动态 import pages（反向边）。页面预载走 @/router/preload。',
        },
        {
          selector: "TSImportType > Literal[value=/(^|[/])pages([/]|$)/]",
          message:
            'components/services 不得用 inline import() 类型引用 pages（反向边）。共享类型下沉到 services/*Types 或 types/。',
        },
      ],
    },
  },
  {
    files: ['src/types/**/*.{ts,tsx}', 'src/utils/**/*.{ts,tsx}'],
    rules: {
      'no-restricted-imports': [
        'error',
        {
          patterns: [
            {
              group: [
                '@/services',
                '@/services/**',
                '**/services',
                '**/services/**',
              ],
              message:
                'types/utils 不得 import services（反向边）。共享类型放 types/，纯函数与请求基础设施的拆环见 suppressions 存量清单。',
            },
          ],
        },
      ],
      'no-restricted-syntax': [
        'error',
        {
          selector: "ImportExpression[source.value=/(^|[/])services([/]|$)/]",
          message: 'types/utils 不得动态 import services（反向边）。',
        },
        {
          selector: "TSImportType > Literal[value=/(^|[/])services([/]|$)/]",
          message:
            'types/utils 不得用 inline import() 类型引用 services（反向边）。共享类型放 types/。',
        },
      ],
    },
  },
  eslintConfigPrettier,
)
