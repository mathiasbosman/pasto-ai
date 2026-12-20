# PASTO — Development Guidelines

## General principles

- Prefer simplicity, reliability and maintainability.
- Avoid overengineering and premature abstractions.
- Reuse existing functionality before introducing new dependencies.
- Keep changes focused and avoid unrelated refactoring.
- Use English for source code, comments and documentation.
- Verify assumptions against existing code and official documentation.

## Technology

- Java 21
- Spring Boot 3.5.x
- Maven
- React, TypeScript and Vite
- Tailwind CSS
- Three.js and React Three Fiber
- Docker Compose

## Backend

- Prefer constructor injection.
- Prefer records for immutable DTOs.
- Maintain clear separation of responsibilities.
- Use structured logging.
- Keep API contracts explicit and consistent.
- Include automated tests for business logic.

## Frontend

- Enable strict TypeScript.
- Prefer small, composable components.
- Separate UI, state management and external integrations.
- Prioritize visual quality and performance.
- Clean up WebGL, audio and network resources.
- Avoid unnecessary dependencies.

## Security

- Never commit credentials, tokens or private keys.
- Keep permanent AI API keys server-side.
- Apply least-privilege principles.
- Never activate microphones without user consent.
- Never log sensitive user data by default.

## Infrastructure

- The application must be self-hostable using Docker Compose.
- Do not require GPU access for the initial application.
- Do not modify external infrastructure without explicit approval.
- Do not commit, push or deploy without explicit approval.

## Workflow

- Understand existing code before making changes.
- Run relevant tests, builds and linting.
- Report known limitations and failed checks honestly.
- Keep documentation aligned with the implementation.
- Do not report unverified functionality as working.