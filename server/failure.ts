export class Failure extends Error {
  statusCode: number;
  constructor(status: number, message: string, options?: ErrorOptions) {
    super(message, options);
    this.statusCode = status;
  }
}
